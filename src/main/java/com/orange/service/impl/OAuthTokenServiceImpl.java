package com.orange.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.config.OAuthProperties;
import com.orange.common.context.UserSessionResolver;
import com.orange.common.enums.OAuthGrantType;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.LogUtil;
import com.orange.common.util.OAuthUtil;
import com.orange.common.util.RedisKeyUtil;
import com.orange.common.util.SignUtil;
import com.orange.entity.dto.oauth.LoginTicketRequest;
import com.orange.entity.po.OAuthClient;
import com.orange.entity.po.OAuthGrant;
import com.orange.entity.po.UserInfo;
import com.orange.entity.vo.oauth.ConsentInfoVO;
import com.orange.entity.vo.oauth.LoginTicketVO;
import com.orange.entity.vo.oauth.OAuthClientGrantGroupVO;
import com.orange.entity.vo.oauth.OAuthGrantItemVO;
import com.orange.entity.vo.oauth.OAuthTokenVO;
import com.orange.entity.vo.oauth.OAuthUserScopeVO;
import com.orange.entity.vo.oauth.RefreshGrantVO;
import com.orange.entity.vo.oauth.UserInfoVO;
import com.orange.mapper.oauth.OAuthClientMapper;
import com.orange.mapper.oauth.OAuthGrantMapper;
import com.orange.mapper.oauth.OAuthUserScopeMapper;
import com.orange.mapper.user.UserInfoMapper;
import com.orange.service.OAuthTokenService;
import com.orange.service.OAuthTokenStore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * OAuth2 授权服务器核心实现（自研授权码模式）
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li>授权码与令牌均存 Redis，删除 key 即吊销</li>
 *   <li>授权码在全部安全校验通过后由 Lua 原子消费，非法请求不能提前烧毁合法 code</li>
 *   <li>授权码绑定客户端与回调地址，防止跨客户端盗用</li>
 *   <li>PKCE S256 校验；客户端强制 PKCE 时未携带 challenge 直接拒绝</li>
 *   <li>refresh_token 支持两种模型，由客户端 {@code rotate_refresh_token} 开关决定：
 *       默认固定凭证（有效期内可反复刷新，只签发新 access_token，不删除不换发）；
 *       开启轮转后刷新换发新 refresh_token，旧值立即失效并留轮转墓碑，
 *       宽限期外重放旧值即判定泄露并作废整条令牌家族</li>
 * </ul>
 *
 * @author UserCenter
 */
@Service
public class OAuthTokenServiceImpl implements OAuthTokenService {

    private final OAuthClientPolicy clients;
    private final OAuthAuthorization authorization;
    private final OAuthScopes permissions;
    private final OAuthRecords records;
    private final OAuthTokenIndex index;
    private final OAuthGrantMapper oauthGrantMapper;
    private final UserInfoMapper userInfoMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final OAuthTokenStore oauthTokenStore;
    private final OAuthProperties oauthProperties;

    public OAuthTokenServiceImpl(OAuthClientMapper oauthClientMapper, OAuthGrantMapper oauthGrantMapper,
                                 OAuthUserScopeMapper oauthUserScopeMapper,
                                 UserInfoMapper userInfoMapper,
                                 StringRedisTemplate stringRedisTemplate, ObjectMapper objectMapper,
                                 OAuthTokenStore oauthTokenStore, OAuthProperties oauthProperties) {
        this.oauthGrantMapper = oauthGrantMapper;
        this.userInfoMapper = userInfoMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.oauthTokenStore = oauthTokenStore;
        this.oauthProperties = oauthProperties;
        this.clients = new OAuthClientPolicy(oauthClientMapper);
        this.records = new OAuthRecords(stringRedisTemplate, objectMapper);
        this.index = new OAuthTokenIndex(stringRedisTemplate, records);
        this.permissions = new OAuthScopes(clients, oauthUserScopeMapper, oauthGrantMapper, index);
        this.authorization = new OAuthAuthorization(clients, permissions,
                new UserSessionResolver(stringRedisTemplate, objectMapper), records,
                stringRedisTemplate, oauthTokenStore, oauthProperties);
    }

    @Override
    public LoginTicketVO createLoginTicket(LoginTicketRequest params, HttpServletRequest request) {
        return authorization.createLoginTicket(params, request);
    }

    @Override
    public String buildAuthorizeRedirectUrl(String responseType, String clientId, String redirectUri, String scope,
                                            String state, String codeChallenge, String codeChallengeMethod,
                                            HttpServletRequest request) {
        return authorization.buildAuthorizeRedirectUrl(responseType, clientId, redirectUri, scope, state,
                codeChallenge, codeChallengeMethod, request);
    }

    @Override
    public String createAuthorizationCode(String clientId, String redirectUri, String scope,
                                          String codeChallenge, String codeChallengeMethod, Long uid) {
        return authorization.createAuthorizationCode(clientId, redirectUri, scope,
                codeChallenge, codeChallengeMethod, uid);
    }

    @Override
    public String buildConsentRedirectUrl(String clientId, String redirectUri, String scope,
                                          String state, String codeChallenge, String codeChallengeMethod, Long uid) {
        return authorization.buildConsentRedirectUrl(clientId, redirectUri, scope, state,
                codeChallenge, codeChallengeMethod, uid);
    }

    @Override
    public ConsentInfoVO getConsentInfo(String pendingId, HttpServletRequest request) {
        return authorization.getConsentInfo(pendingId, request);
    }

    @Override
    public String confirmAuthorization(String pendingId, boolean approve, List<String> scopes, HttpServletRequest request) {
        return authorization.confirmAuthorization(pendingId, approve, scopes, request);
    }

    /**
     * 授权码兑换令牌（grant_type=authorization_code）。
     *
     * <p>核心安全设计：<b>先只读校验，全部通过后才原子消费授权码</b>。
     * 客户端归属、回调地址、客户端认证、grant 配置、PKCE 任意一项失败都不会改动 Redis 状态，
     * 否则攻击者可用错误的 code_verifier 反复请求，把合法客户端尚未兑换的 code 提前烧毁（拒绝服务）。</p>
     *
     * <p>并发兑换由 Lua 的 compare-and-delete 保证只有一个请求成功，其余按“授权码已被使用”拒绝。</p>
     *
     * @param clientId     客户端 ID，必须与签发授权码时一致
     * @param clientSecret 客户端密钥（机密客户端必填，公共客户端传空）
     * @param code         授权码明文
     * @param redirectUri  回调地址，必须与授权时绑定的值完全一致
     * @param codeVerifier PKCE code_verifier，用于校验 code_challenge
     * @return 令牌响应（是否含 refresh_token 取决于客户端是否登记 refresh_token grant）
     */
    @Override
    public OAuthTokenVO exchangeToken(String clientId, String clientSecret, String code,
                                      String redirectUri, String codeVerifier) {
        if (!StringUtils.hasText(code)) {
            throw new BusinessException(ResultCode.OAUTH_CODE_INVALID, "缺少授权码");
        }

        // 1. 只读取、不消费授权码。客户端、回调地址、认证和 PKCE 全部通过之前，
        // 任何失败请求都不能改变 Redis 状态，否则攻击者可用错误 verifier 提前烧毁 code。
        String rawRecord = oauthTokenStore.readAuthorizationCode(code);
        if (rawRecord == null) {
            // 区分“已使用”与“不存在/已过期”，便于客户端判断是否遭到重放
            if (oauthTokenStore.isAuthorizationCodeUsed(code)) {
                throw new BusinessException(ResultCode.OAUTH_CODE_REUSED);
            }
            throw new BusinessException(ResultCode.OAUTH_CODE_INVALID);
        }
        Map<String, Object> record = records.decode(rawRecord);

        // 2. 授权码只能由原客户端、在授权时绑定的完整 redirect_uri 下兑换。
        //    redirect_uri 做全等比较（不允许拼接参数或部分匹配），防止授权码被转发到其他地址。
        if (!Objects.equals(clientId, record.get("clientId"))) {
            throw new BusinessException(ResultCode.OAUTH_CODE_INVALID, "授权码与客户端不匹配");
        }
        if (!Objects.equals(redirectUri, record.get("redirectUri"))) {
            throw new BusinessException(ResultCode.OAUTH_CODE_INVALID, "回调地址与授权时不一致");
        }

        // 3. 即使签发 code 时已经检查过，也必须在兑换时重新检查客户端状态与 grant。
        // 两个步骤之间客户端可能被停用，或数据库配置可能已被管理员调整。
        // authenticateClient 按 auth_methods 严格认证，公共客户端不接受 client_secret。
        OAuthClient client = clients.requireEnabledClient(clientId);
        clients.requireGrantAllowed(client, OAuthGrantType.AUTHORIZATION_CODE);
        clients.authenticateClient(client, clientSecret);

        // 4. PKCE 校验。公共客户端在签发阶段必然绑定 challenge；这里验证 verifier
        // 后才允许进入原子消费步骤。
        String storedChallenge = (String) record.get("codeChallenge");
        if (StringUtils.hasText(storedChallenge)) {
            // 用 S256 重新计算 code_verifier 摘要，与签发时保存的 challenge 全等比较
            if (!StringUtils.hasText(codeVerifier) || !storedChallenge.equals(OAuthUtil.pkceS256(codeVerifier))) {
                throw new BusinessException(ResultCode.OAUTH_PKCE_INVALID);
            }
        } else if (clients.isPkceRequired(client)) {
            // 防御历史脏数据：即使旧版本曾为公共客户端签发过未绑定 challenge 的 code，
            // 新版本也不能在兑换阶段接受它。
            throw new BusinessException(ResultCode.OAUTH_PKCE_INVALID, "授权码未绑定 PKCE challenge");
        }

        // 旧权限的授权码按已过期处理，不消费、不改写，交由原 TTL 清理。
        String scope = OAuthScopes.requireStoredScope((String) record.get("scope"), ResultCode.OAUTH_CODE_INVALID);
        // 5. compare-and-delete 由 Lua 原子完成。并发请求可能同时完成上述只读校验，
        // 但最终只有一个请求能删除匹配记录并写入 used 标记。
        // 传入 rawRecord 是为了让脚本比较“业务层校验过的正是即将删除的记录”，避免中间被替换。
        if (!oauthTokenStore.consumeAuthorizationCode(code, rawRecord, oauthProperties.getAuthorizationCodeTtlSeconds())) {
            throw new BusinessException(ResultCode.OAUTH_CODE_REUSED);
        }

        // 6. 授权码成功消费后签发令牌。是否附带 refresh token 由客户端登记值决定。
        Long uid = ((Number) record.get("uid")).longValue();
        requireExistingUser(uid);
        return issueTokens(client, uid, scope, false);
    }

    /**
     * 刷新令牌（grant_type=refresh_token）。
     *
     * <p>refresh_token 有两种模型，由客户端的 {@code rotate_refresh_token} 开关决定：</p>
     * <ul>
     *   <li><b>固定凭证（默认）</b>：有效期内可反复刷新，刷新只签发新的 access_token，
     *       既不改写也不换发 refresh_token；吊销 refresh_token 只让自身失效，此前派生的 access
     *       由各自 TTL 与反向索引惰性清理自然收敛。</li>
     *   <li><b>轮转</b>：刷新同时换发新的 refresh_token（旧值立即失效）并留下轮转墓碑；
     *       宽限期外再次使用旧值即判定为凭证泄露，整条令牌家族（含派生 access）一并作废。</li>
     * </ul>
     *
     * <p>安全顺序同样是“先只读校验，再原子写入”：客户端归属、状态、认证、grant 全部通过后，
     * 才由 Lua 以“校验 refresh 仍有效 + 写新 access（+ 轮转换发）”作为一次原子状态转换。</p>
     *
     * @param clientId     客户端 ID，必须与 refresh_token 的归属一致
     * @param clientSecret 客户端密钥（机密客户端必填）
     * @param refreshToken refresh_token 明文
     * @return 令牌响应（固定凭证模式只含新 access_token；轮转模式另含换发出的 refresh_token）
     */
    @Override
    public OAuthTokenVO refreshToken(String clientId, String clientSecret, String refreshToken) {
        if (!StringUtils.hasText(refreshToken)) {
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID, "缺少 refresh_token");
        }

        // 1. 读取原始 JSON（只读）。Lua 稍后会比较完全相同的文本，以确认业务层验证过的
        // 正是即将消费的记录，而不是并发期间被替换过的值。
        String rawRecord = oauthTokenStore.readRefreshToken(refreshToken);

        // 2. 客户端状态、认证方式和 refresh_token grant 校验。除原有的安全意义外，
        // 轮转分支与重放判定同样依赖客户端配置，因此先完成这一层校验再决定走哪条分支；
        // 两者都只在全部校验通过后才会改动令牌数据。
        OAuthClient client = clients.requireEnabledClient(clientId);
        clients.requireGrantAllowed(client, OAuthGrantType.REFRESH_TOKEN);
        clients.authenticateClient(client, clientSecret);

        // 3. 记录不存在：可能是刚被轮转的旧凭证被重放，也可能是从未签发或已过期的令牌。
        // 交由重放判定区分：没有轮转墓碑时与改造前一致，直接按无效令牌返回。
        if (rawRecord == null) {
            return handleRotatedRefreshReplay(client, refreshToken);
        }

        // 4. 先校验令牌归属，再继续后续流程
        Map<String, Object> record = records.decode(rawRecord);
        if (!Objects.equals(clientId, record.get("clientId"))) {
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID, "刷新令牌与客户端不匹配");
        }

        // 5. 预生成新 access token 和 JSON。生成动作没有外部副作用；只有 Lua 成功后
        // 这些值才会出现在 Redis 和响应中，因此失败请求不会留下半成品令牌。
        Long uid = ((Number) record.get("uid")).longValue();
        String scope = OAuthScopes.requireStoredScope((String) record.get("scope"), ResultCode.OAUTH_TOKEN_INVALID);
        long accessTtl = resolveAccessTokenTtl(client);
        String newAccessToken = OAuthUtil.generateToken();
        requireExistingUser(uid);

        // 6. 固定凭证模式：refresh_token 不删除不换发，失败说明它已被吊销或失效，返回 90009
        if (!isRefreshRotationEnabled(client)) {
            OAuthTokenStore.RefreshAccessRequest request = new OAuthTokenStore.RefreshAccessRequest(
                    refreshToken, rawRecord,
                    newAccessToken, records.encode(createAccessRecord(client, uid, scope)), accessTtl,
                    uid);
            if (!oauthTokenStore.issueAccessFromRefresh(request)) {
                throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID, "刷新令牌已失效或已被吊销");
            }
            // 刷新只签发新 access_token：refresh_token 未变、scope 未变，均无需回传
            index.cleanupExpiredMembers(uid);
            return buildTokenResponse(newAccessToken, null, accessTtl, null);
        }

        // 7. 轮转模式：撤旧凭证 + 换发新凭证 + 写重放墓碑，由 Lua 一次原子完成
        return rotateRefreshToken(client, refreshToken, rawRecord, uid, scope, accessTtl, newAccessToken);
    }

    /**
     * 执行 refresh_token 轮转并组装响应。
     *
     * <p>Lua 报告“旧记录与快照不一致”时有两种可能：并发刷新（另一请求刚完成轮转）或
     * 记录内容在同瞬间被其他流程改写（如用户调整授权范围会重写记录）。后者用新快照重试
     * 一次即可成功，因此这里先重读记录再判断，避免把范围同步误判成凭证重放。</p>
     *
     * @param client         已通过认证的客户端
     * @param oldRefreshToken 旧 refresh_token 明文
     * @param rawRecord      业务层已校验的旧 refresh 原始 JSON
     * @param uid            用户 uid
     * @param scope          授权范围
     * @param accessTtl      新 access 有效期（秒）
     * @param newAccessToken 新 access_token 明文
     * @return 令牌响应（含换发出的 refresh_token）
     */
    private OAuthTokenVO rotateRefreshToken(OAuthClient client, String oldRefreshToken, String rawRecord,
                                            Long uid, String scope, long accessTtl, String newAccessToken) {
        String newRefreshToken = OAuthUtil.generateToken();
        // 家族标识沿轮转链继承；本次改造前签发的历史记录没有该字段，在此现场补一个
        String familyId = resolveFamilyId(rawRecord);
        long refreshTtl = resolveRefreshTokenTtl(client);
        String accessJson = records.encode(createAccessRecord(client, uid, scope));
        String refreshJson = records.encode(createRefreshRecord(client, uid, scope, familyId));
        String tombstoneJson = records.encode(createRotationTombstone(client.getId(), uid, familyId));

        String snapshot = rawRecord;
        long result = OAuthTokenStore.ROTATE_STALE;
        // 最多两次：首次使用业务层快照；若记录恰好被并发流程改写，则用新快照重试一次
        for (int attempt = 0; attempt < 2; attempt++) {
            result = oauthTokenStore.rotateRefresh(new OAuthTokenStore.RotateRefreshRequest(
                    oldRefreshToken, snapshot,
                    newAccessToken, accessJson, accessTtl,
                    newRefreshToken, refreshJson, refreshTtl,
                    uid, familyId, tombstoneJson, oauthProperties.getRefreshRotationGraceSeconds()));
            if (result != OAuthTokenStore.ROTATE_STALE) {
                break;
            }
            String latest = oauthTokenStore.readRefreshToken(oldRefreshToken);
            if (latest == null || latest.equals(snapshot)) {
                break;
            }
            snapshot = latest;
        }

        if (result == OAuthTokenStore.ROTATE_STALE) {
            // 旧凭证已不在：交由重放判定区分并发落败/响应丢失重试与凭证泄露
            return handleRotatedRefreshReplay(client, oldRefreshToken);
        }
        if (result != OAuthTokenStore.ROTATE_SUCCESS) {
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID, "刷新令牌已失效或已被吊销");
        }

        // 台账沿用同一条记录：只替换摘要与家族标识，授权时间与到期时间不变，刷新不会新增条目
        rotateGrantTokenHash(oldRefreshToken, newRefreshToken, familyId);
        index.cleanupExpiredMembers(uid);
        LogUtil.debug(OAuthTokenServiceImpl.class, "[OAuth] 轮转刷新令牌: clientId={}, uid={}, familyId={}",
                client.getId(), uid, familyId);
        return buildTokenResponse(newAccessToken, newRefreshToken, accessTtl, null);
    }

    /**
     * 处理“refresh 记录已不存在”的刷新请求：区分未知令牌、并发落败/重试与凭证泄露。
     *
     * <p>只有轮转墓碑中的客户端与本次已认证的客户端一致时才进入泄露判定，避免跨客户端
     * 探测造成误伤。宽限期内（幂等副本仍在）返回上次换发的新 refresh_token，让响应丢失后的
     * 重试与并发刷新落败方拿到同一份凭证；宽限期外再次使用旧值则判定为凭证泄露，
     * 作废整条令牌家族。</p>
     *
     * @param client          已通过认证的客户端
     * @param oldRefreshToken 请求携带的旧 refresh_token 明文
     * @return 宽限期内命中的幂等响应
     */
    private OAuthTokenVO handleRotatedRefreshReplay(OAuthClient client, String oldRefreshToken) {
        String tombstoneJson = stringRedisTemplate.opsForValue()
                .get(RedisKeyUtil.oauthRefreshUsed(oldRefreshToken));
        if (tombstoneJson == null) {
            // 无轮转记录：从未签发、已过期或已被吊销，与改造前行为一致，仅报无效
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID);
        }
        Map<String, Object> tombstone = records.decode(tombstoneJson);
        if (!Objects.equals(client.getId(), tombstone.get("clientId"))) {
            // 墓碑属于其他客户端：既不泄露判定结果，也不做任何吊销
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID);
        }
        long rotatedAt = ((Number) tombstone.get("rotatedAt")).longValue();
        long elapsedSeconds = System.currentTimeMillis() / 1000 - rotatedAt;
        String nextRefreshToken = stringRedisTemplate.opsForValue()
                .get(RedisKeyUtil.oauthRefreshNext(oldRefreshToken));
        if (nextRefreshToken != null && elapsedSeconds >= 0 && elapsedSeconds <= oauthProperties.getRefreshRotationGraceSeconds()) {
            LogUtil.info(OAuthTokenServiceImpl.class,
                    "[OAuth] 宽限期内重放旧刷新令牌，返回同一份新凭证: clientId={}, elapsedSeconds={}",
                    client.getId(), elapsedSeconds);
            return issueAccessForReplay(client, tombstone, nextRefreshToken);
        }
        revokeTokenFamily(client.getId(), tombstone, elapsedSeconds);
        throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID, "刷新令牌已被使用，授权已失效");
    }

    /**
     * 宽限期内重放旧凭证时补签 access_token，并原样返回上次换发出的 refresh_token
     *
     * @param client           已通过认证的客户端
     * @param tombstone        轮转墓碑字段
     * @param nextRefreshToken 上次轮转换发出的 refresh_token
     * @return 令牌响应（新 access + 同一 refresh）
     */
    private OAuthTokenVO issueAccessForReplay(OAuthClient client, Map<String, Object> tombstone,
                                              String nextRefreshToken) {
        String nextRecordJson = oauthTokenStore.readRefreshToken(nextRefreshToken);
        if (nextRecordJson == null) {
            // 新凭证也已失效（整族已被吊销或已过期）：不能再换发，按无效令牌处理
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID);
        }
        Map<String, Object> record = records.decode(nextRecordJson);
        Long uid = ((Number) record.get("uid")).longValue();
        String scope = OAuthScopes.requireStoredScope((String) record.get("scope"), ResultCode.OAUTH_TOKEN_INVALID);
        long accessTtl = resolveAccessTokenTtl(client);
        String accessToken = OAuthUtil.generateToken();
        requireExistingUser(uid);
        records.put(RedisKeyUtil.oauthAccess(accessToken), createAccessRecord(client, uid, scope), accessTtl);
        stringRedisTemplate.opsForSet().add(
                RedisKeyUtil.uidOauth(uid), OAuthTokenIndex.ACCESS_MEMBER_PREFIX + accessToken);
        // 补签的 access 同属该家族，供后续整族吊销时一并作废
        index.addFamilyMember((String) tombstone.get("familyId"),
                OAuthTokenIndex.ACCESS_MEMBER_PREFIX + accessToken, accessTtl);
        return buildTokenResponse(accessToken, nextRefreshToken, accessTtl, null);
    }

    /**
     * 判定 refresh_token 被重放后作废整条令牌家族。
     *
     * <p>顺序与按应用撤销一致：台账先置吊销（“我的授权”列表立即收敛），再按家族索引
     * 删除同族全部 access/refresh 并从 uid 反向索引摘除成员。这是安全响应而非用户请求的
     * 清理动作，Redis 异常只告警，调用方最终仍收到统一的 90009。</p>
     *
     * @param clientId       已认证的客户端 ID
     * @param tombstone      轮转墓碑字段
     * @param elapsedSeconds 距本次轮转的秒数
     */
    private void revokeTokenFamily(String clientId, Map<String, Object> tombstone, long elapsedSeconds) {
        String familyId = (String) tombstone.get("familyId");
        Object uidObj = tombstone.get("uid");
        Long uid = uidObj == null ? null : ((Number) uidObj).longValue();
        LogUtil.warn(OAuthTokenServiceImpl.class,
                "[OAuth] 检测到刷新令牌重放，作废整条令牌家族: clientId={}, uid={}, familyId={}, elapsedSeconds={}",
                clientId, uid, familyId, elapsedSeconds);
        try {
            if (StringUtils.hasText(familyId)) {
                oauthGrantMapper.markRevokedByFamily(familyId);
            } else if (uid != null) {
                // 历史数据缺少家族标识：退化为按用户+应用吊销，避免漏吊销
                oauthGrantMapper.markRevokedByUidAndClient(uid, clientId);
            }
        } catch (Exception e) {
            LogUtil.warn(OAuthTokenServiceImpl.class, "[OAuth] 更新重放家族的台账状态失败: familyId={}", familyId, e);
        }
        index.revokeFamily(familyId, uid);
    }

    /**
     * 令牌签发统一入口：按授权类型分发到授权码兑换/令牌刷新，不支持的类型直接拒绝
     *
     * @param grantType    授权类型：authorization_code / refresh_token
     * @param clientId     客户端 ID
     * @param clientSecret 客户端密钥（公共客户端传空）
     * @param code         授权码（authorization_code 时必填）
     * @param redirectUri  回调地址（authorization_code 时必填）
     * @param codeVerifier PKCE code_verifier
     * @param refreshToken 刷新令牌（refresh_token 时必填）
     * @return 令牌响应
     */
    @Override
    public OAuthTokenVO issueToken(String grantType, String clientId, String clientSecret,
                                   String code, String redirectUri, String codeVerifier, String refreshToken) {
        // 1. 授权码兑换：校验授权码/回调地址/客户端认证/PKCE 后签发令牌
        if ("authorization_code".equals(grantType)) {
            LogUtil.debug(OAuthTokenServiceImpl.class, "[OAuth] 授权码换令牌: clientId={}, redirectUri={}, codeVerifier={}",
                    clientId, redirectUri, StringUtils.hasText(codeVerifier) ? "yes" : "no");
            return exchangeToken(clientId, clientSecret, code, redirectUri, codeVerifier);
        }
        // 2. 刷新令牌：签发新 access_token（refresh_token 固定复用，不换发）
        if ("refresh_token".equals(grantType)) {
            LogUtil.debug(OAuthTokenServiceImpl.class, "[OAuth] 刷新令牌: clientId={}", clientId);
            return refreshToken(clientId, clientSecret, refreshToken);
        }
        // 3. 其他授权类型一律拒绝
        LogUtil.warn(OAuthTokenServiceImpl.class, "[OAuth] 不支持的 grant_type: {}", grantType);
        throw new BusinessException(ResultCode.OAUTH_GRANT_INVALID);
    }

    /**
     * 解析一枚仍有效的 refresh_token（与直签 access_token 共用同一份 Redis 记录与校验口径）
     *
     * <p>解析后检查账户仍存在，不校验客户端启用状态与直连认证准入，也不消费/轮转凭证——这些由各调用方
     * 按自己的准入规则追加。PAT 签发链路复用本方法，避免复制一套凭证解析逻辑造成口径漂移。</p>
     *
     * @param refreshToken 刷新令牌明文
     * @return 令牌主体
     */
    @Override
    public RefreshTokenPrincipal resolveRefreshToken(String refreshToken) {
        if (!StringUtils.hasText(refreshToken)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "refresh_token 不能为空");
        }
        String rawRecord = oauthTokenStore.readRefreshToken(refreshToken.trim());
        if (rawRecord == null) {
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID);
        }
        Map<String, Object> record = records.decode(rawRecord);
        Long uid = numberToLong(record.get("uid"));
        String clientId = stringValue(record.get("clientId"));
        if (uid == null || !StringUtils.hasText(clientId)) {
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID);
        }
        String scope = OAuthScopes.requireStoredScope(stringValue(record.get("scope")), ResultCode.OAUTH_TOKEN_INVALID);
        requireExistingUser(uid);
        return new RefreshTokenPrincipal(uid, clientId, scope, stringValue(record.get("familyId")));
    }

    @Override
    public String resolveSelfIssuedScopeWithin(String heldScope, String requestedScope) {
        return permissions.resolveSelfIssuedScopeWithin(heldScope, requestedScope);
    }

    /**
     * 直连登录兑换令牌：无条件签发 access_token 与 refresh_token。
     *
     * <p>与授权码流程的差异见接口注释。这里刻意不调用 {@code isGrantAllowed}：
     * 调用方权限已由直连认证开关（direct_auth_enabled）在 AuthService 侧校验，
     * 若仍要求客户端登记 refresh_token grant，会出现"已开通直连却拿不到刷新凭证"
     * 的配置陷阱。授权范围取客户端登记全量（直连流程没有 scope 协商环节）。</p>
     *
     * @param clientId 客户端 ID
     * @param uid      用户 uid
     * @return 令牌响应（access_token + refresh_token）
     */
    @Override
    public OAuthTokenVO issueDirectToken(String clientId, Long uid) {
        requireExistingUser(uid);
        // 1. 重新加载客户端：兑换瞬间客户端可能已被停用或封禁
        OAuthClient client = clients.requireEnabledClient(clientId);
        // 直连流程没有 scope 协商环节，传 null 即取客户端登记的全部范围，
        // 但若该用户自定义过授权范围，则按自定义范围签发（下次登录自动延续用户的选择）
        String scope = permissions.resolveGrantScope(client, null, uid);
        return issueTokens(client, uid, scope, true);
    }

    /**
     * 迁移兑换签发：现场签发一对全新令牌，并原子替换上一轮迁移凭证。
     *
     * <p>与直连签发的差异：access/refresh 记录写入、反向索引登记、上一轮迁移凭证的
     * 撤销与“当前迁移凭证”映射的更新，全部由 Lua 脚本一次完成
     * （见 {@link OAuthTokenStore#issueMigratedToken}），故并发重复兑换不会堆积凭证。</p>
     *
     * @param clientId 客户端 ID
     * @param uid      用户 uid
     * @return 令牌响应（access_token + refresh_token）
     */
    @Override
    public OAuthTokenVO issueMigratedToken(String clientId, Long uid) {
        requireExistingUser(uid);
        // 1. 重新加载客户端：兑换瞬间客户端可能已被停用或封禁
        OAuthClient client = clients.requireEnabledClient(clientId);
        String scope = permissions.normalizeScope(client, null);
        long accessTtl = resolveAccessTokenTtl(client);
        long refreshTtl = resolveRefreshTokenTtl(client);

        // 2. 生成令牌并先序列化记录文本，交由 Lua 原子完成「撤旧 + 写新 + 写映射」
        String accessToken = OAuthUtil.generateToken();
        String refreshToken = OAuthUtil.generateToken();
        // 开启轮转的客户端在签发时即确定家族标识，之后每次轮转都继承同一个家族
        String familyId = isRefreshRotationEnabled(client) ? OAuthUtil.generateToken() : null;
        OAuthTokenStore.MigrateIssueRequest request = new OAuthTokenStore.MigrateIssueRequest(
                clientId, uid,
                accessToken, records.encode(createAccessRecord(client, uid, scope)), accessTtl,
                refreshToken, records.encode(createRefreshRecord(client, uid, scope, familyId)), refreshTtl);
        OAuthTokenStore.MigrateIssueResult result = oauthTokenStore.issueMigratedToken(request);
        if (!result.success()) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "迁移令牌签发失败");
        }

        // 3. 台账：先把被本次替换撤销的上一轮迁移凭证置为已吊销，再登记本次授权
        if (result.revokedRefreshToken() != null) {
            try {
                oauthGrantMapper.markRevokedByTokenHash(SignUtil.sha256(result.revokedRefreshToken()));
            } catch (Exception e) {
                LogUtil.warn(OAuthTokenServiceImpl.class,
                        "[OAuth] 更新被替换迁移凭证的台账状态失败: clientId={}, uid={}", clientId, uid, e);
            }
        }
        recordGrant(client, uid, scope, refreshToken, refreshTtl, familyId);
        // 迁移脚本不维护家族索引，这里补登记首发凭证，使轮转后仍能整族吊销
        index.addFamilyMember(familyId, OAuthTokenIndex.REFRESH_MEMBER_PREFIX + refreshToken, refreshTtl);
        index.addFamilyMember(familyId, OAuthTokenIndex.ACCESS_MEMBER_PREFIX + accessToken, accessTtl);

        index.cleanupExpiredMembers(uid);
        LogUtil.debug(OAuthTokenServiceImpl.class, "[OAuth] 迁移兑换签发令牌: clientId={}, uid={}", clientId, uid);
        return buildTokenResponse(accessToken, refreshToken, accessTtl, scope);
    }

    /**
     * 吊销令牌（RFC 7009 语义，grant_type 之外的 /oauth/revoke 接口）。
     *
     * <p>支持 access_token 与 refresh_token 两种令牌，由方法内部自动识别类型。
     * 关键约束：令牌必须属于已完成认证的调用客户端，否则不执行任何删除，
     * 避免任何知道令牌字符串的一方越权中断他人会话。</p>
     *
     * <p>接口幂等：令牌不存在、已失效、或不属于当前客户端，都返回成功，防止被用来探测令牌有效性。</p>
     *
     * @param clientId     客户端 ID（调用方身份）
     * @param clientSecret 客户端密钥
     * @param token        待吊销的令牌（access_token 或 refresh_token）
     */
    @Override
    public void revokeToken(String clientId, String clientSecret, String token) {
        // 1. 参数必填校验
        if (!StringUtils.hasText(token)) {
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID, "缺少 token");
        }
        // 2. 客户端认证：吊销的必须是客户端自己名下的令牌
        OAuthClient client = clients.requireEnabledClient(clientId);
        clients.authenticateClient(client, clientSecret);
        // 3. 自动识别令牌类型，并把已认证的 clientId 传入底层归属检查。
        // 不属于当前客户端的 token 必须保持原样，不能因调用方知道 token 字符串就允许越权吊销。
        // 先试 access 再试 refresh：两类 token 都是随机串，只有 Redis 中存在的那个能命中。
        boolean revoked = revokeAccessToken(token, clientId) || revokeRefreshToken(token, clientId);
        // 4. 幂等：不存在、已失效或属于其他客户端都对外表现为成功，避免令牌探测。
        LogUtil.debug(OAuthTokenServiceImpl.class, "[OAuth] 吊销令牌完成: clientId={}, revoked={}", clientId, revoked);
    }

    /**
     * 吊销单个 access_token（存在则删除）
     *
     * @param token            access_token
     * @param expectedClientId 已通过认证的调用方客户端 ID
     * @return 是否实际吊销（存在且已删除）
     */
    private boolean revokeAccessToken(String token, String expectedClientId) {
        Map<String, Object> record = records.get(RedisKeyUtil.oauthAccess(token));
        // 必须先比较归属再执行任何删除或索引变更。false 不区分“不存在”和“不属于”，
        // 上层会按 RFC 7009 的幂等语义统一返回成功。
        if (record == null || !Objects.equals(expectedClientId, record.get("clientId"))) {
            return false;
        }
        stringRedisTemplate.delete(RedisKeyUtil.oauthAccess(token));
        Object uidObj = record.get("uid");
        if (uidObj != null) {
            stringRedisTemplate.opsForSet().remove(RedisKeyUtil.uidOauth(((Number) uidObj).longValue()),
                    OAuthTokenIndex.ACCESS_MEMBER_PREFIX + token);
        }
        return true;
    }

    /**
     * 吊销 refresh_token：只使其本身失效，不级联删除此前派生的 access_token
     * （派生 access 与 refresh 无父子关联记录，由各自 TTL 自然过期、配合反向索引
     * 概率性惰性清理收敛；如需整体中断某客户端对某用户的授权请走 revokeClientAuthorization）
     *
     * @param token            refresh_token
     * @param expectedClientId 已通过认证的调用方客户端 ID
     * @return 是否实际吊销（存在且已删除）
     */
    private boolean revokeRefreshToken(String token, String expectedClientId) {
        Map<String, Object> record = records.get(RedisKeyUtil.oauthRefresh(token));
        // 归属不匹配时不允许触碰，否则可借 refresh token 字符串越权中断另一个客户端的会话。
        if (record == null || !Objects.equals(expectedClientId, record.get("clientId"))) {
            return false;
        }
        Object uidObj = record.get("uid");
        Long uid = uidObj == null ? null : ((Number) uidObj).longValue();
        stringRedisTemplate.delete(RedisKeyUtil.oauthRefresh(token));
        if (uid != null) {
            stringRedisTemplate.opsForSet().remove(RedisKeyUtil.uidOauth(uid), OAuthTokenIndex.REFRESH_MEMBER_PREFIX + token);
        }
        // 同步置台账为已吊销；Redis 已删除即吊销生效，台账更新失败只告警不阻断
        try {
            oauthGrantMapper.markRevokedByTokenHash(SignUtil.sha256(token));
        } catch (Exception e) {
            LogUtil.warn(OAuthTokenServiceImpl.class, "[OAuth] 更新授权台账吊销状态失败: clientId={}", expectedClientId, e);
        }
        return true;
    }

    /**
     * 校验 access_token 并解析其携带的身份信息（资源服务器鉴权入口）。
     *
     * <p>令牌记录本身带有 TTL，Redis 中读不到即视为无效（未签发 / 已过期 / 已吊销），
     * 因此无需额外维护黑名单。</p>
     *
     * @param accessToken access_token 明文
     * @return 令牌主体信息（uid、签发客户端、授权范围）
     */
    @Override
    public OAuthTokenPrincipal resolveAccessToken(String accessToken) {
        if (!StringUtils.hasText(accessToken)) {
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID);
        }
        Map<String, Object> record = records.get(RedisKeyUtil.oauthAccess(accessToken));
        if (record == null) {
            // key 不存在：令牌未签发、已过期或已被吊销（如 revokeClientAuthorization）
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID);
        }
        Long uid = ((Number) record.get("uid")).longValue();
        String scope = OAuthScopes.requireStoredScope((String) record.get("scope"), ResultCode.OAUTH_TOKEN_INVALID);
        return new OAuthTokenPrincipal(uid, (String) record.get("clientId"), scope);
    }

    /**
     * 查询 OAuth 用户信息：查库补齐用户基础资料并组装响应。
     *
     * @param uid      用户 uid
     * @param clientId 签发令牌的客户端 ID
     * @param scope    授权范围
     * @return 用户信息 VO
     */
    @Override
    public UserInfoVO getUserInfo(Long uid, String clientId, String scope) {
        UserInfo user = userInfoMapper.selectById(uid);
        LogUtil.debug(OAuthTokenServiceImpl.class, "[OAuth] 用户信息: uid={}, clientId={}, scope={}", uid, clientId, scope);
        return UserInfoVO.of(new OAuthTokenPrincipal(uid, clientId, scope), user);
    }

    /**
     * 查看当前用户名下全部仍有效的 refresh_token 授权记录（按授权时间倒序）。
     *
     * <p>直接查询授权台账表（LEFT JOIN oauth_client 补齐应用名），由数据库过滤
     * 已吊销与已过期记录；令牌的签发/吊销状态由签发与吊销流程同步到台账，允许最终一致。</p>
     *
     * @param uid 用户 uid
     * @return refresh_token 授权记录列表
     */
    @Override
    public List<OAuthClientGrantGroupVO> listUserRefreshTokens(Long uid) {
        // 扁平查询结果已按授权时间倒序：分组后每组/组内条目天然保持该顺序
        List<RefreshGrantVO> grants = oauthGrantMapper.selectValidGrants(uid);
        // LinkedHashMap 保证应用分组顺序与查询结果一致（按最近一次授权时间倒序）
        Map<String, OAuthClientGrantGroupVO> groups = new LinkedHashMap<>();
        for (RefreshGrantVO grant : grants) {
            OAuthClientGrantGroupVO group = groups.get(grant.getClientId());
            if (group == null) {
                // 首次遇到该客户端：新建分组，后续同客户端的授权记录直接追加
                group = new OAuthClientGrantGroupVO();
                group.setClientId(grant.getClientId());
                group.setClientName(grant.getClientName());
                groups.put(grant.getClientId(), group);
            }
            // 组内条目只暴露前端需要的字段（scope/授权时间/剩余有效期），不泄露令牌摘要
            OAuthGrantItemVO item = new OAuthGrantItemVO();
            item.setScope(grant.getScope());
            item.setCreatedAt(grant.getCreatedAt());
            item.setExpiresInSeconds(grant.getExpiresInSeconds());
            group.getGrants().add(item);
        }
        return new ArrayList<>(groups.values());
    }

    /**
     * 撤销指定用户对某应用（OAuth 客户端）的授权（按应用整体撤销，幂等）
     *
     * <p>先把授权台账按 uid+clientId 置为已吊销（成功后列表即不再展示该应用）；
     * 再遍历 uid 反向索引，按记录归属删除该 clientId 的全部 access/refresh token。
     * Redis 操作异常会向上抛出，可由调用方重试收敛（重试幂等，不会产生脏数据）。</p>
     *
     * @param uid      用户 uid
     * @param clientId 客户端 ID
     */
    @Override
    public void revokeClientAuthorization(Long uid, String clientId) {
        // 1. 台账先置为已吊销：列表/统计立即收敛；无记录时也幂等成功
        oauthGrantMapper.markRevokedByUidAndClient(uid, clientId);
        index.revokeClient(uid, clientId);
    }

    @Override
    public OAuthUserScopeVO getUserScopeInfo(Long uid, String clientId) {
        return permissions.getUserScopeInfo(uid, clientId);
    }

    @Override
    public void grantUserScopes(Long uid, String clientId, List<String> scopes) {
        permissions.grantUserScopes(uid, clientId, scopes);
    }

    @Override
    public void revokeUserScopes(Long uid, String clientId, List<String> scopes) {
        permissions.revokeUserScopes(uid, clientId, scopes);
    }

    /**
     * 记录一次 refresh_token 授权到台账表
     *
     * <p>令牌仍在 Redis 中签发；台账供“我的授权”列表与审计查询。写入失败不阻断签发，
     * 只记录告警，避免数据库故障拖垮核心令牌流程。</p>
     *
     * @param client        签发令牌的客户端
     * @param uid           用户 uid
     * @param scope         授权范围
     * @param refreshToken  refresh_token 明文（只存摘要）
     * @param refreshTtl    有效期（秒）
     * @param familyId      令牌家族标识；未开启轮转时为 null，不写入该列
     */
    private void recordGrant(OAuthClient client, Long uid, String scope,
                             String refreshToken, long refreshTtl, String familyId) {
        try {
            OAuthGrant grant = new OAuthGrant();
            grant.setUid(uid);
            grant.setClientId(client.getId());
            grant.setScope(scope);
            grant.setTokenHash(SignUtil.sha256(refreshToken));
            grant.setFamilyId(familyId);
            LocalDateTime now = LocalDateTime.now();
            grant.setIssueTime(now);
            grant.setExpireTime(now.plusSeconds(refreshTtl));
            grant.setRevoked(0);
            oauthGrantMapper.insert(grant);
        } catch (Exception e) {
            LogUtil.warn(OAuthTokenServiceImpl.class, "[OAuth] 写入授权台账失败: uid={}, clientId={}",
                    uid, client.getId(), e);
        }
    }

    /** 直连登录总是签发刷新令牌，授权码登录按客户端登记的 grant 类型决定。 */
    private OAuthTokenVO issueTokens(OAuthClient client, Long uid, String scope, boolean directLogin) {
        long accessTtl = resolveAccessTokenTtl(client);

        // 1. access_token：写令牌记录（uid/clientId/scope，TTL 由客户端或全局默认决定）
        String accessToken = OAuthUtil.generateToken();
        records.put(RedisKeyUtil.oauthAccess(accessToken), createAccessRecord(client, uid, scope), accessTtl);
        // 同步登记 uid 反向索引，供“按用户整体撤销某应用”时定位令牌
        stringRedisTemplate.opsForSet().add(
                RedisKeyUtil.uidOauth(uid), OAuthTokenIndex.ACCESS_MEMBER_PREFIX + accessToken);

        // 2. refresh_token 按客户端登记能力决定是否签发（grant_types 参与实际判断，而非仅展示）
        String refreshToken = null;
        // 开启轮转的客户端在签发时即确定家族标识，之后每次轮转都继承同一个家族
        String familyId = isRefreshRotationEnabled(client) ? OAuthUtil.generateToken() : null;
        if (directLogin || clients.isGrantAllowed(client, OAuthGrantType.REFRESH_TOKEN)) {
            long refreshTtl = resolveRefreshTokenTtl(client);
            refreshToken = OAuthUtil.generateToken();
            records.put(RedisKeyUtil.oauthRefresh(refreshToken),
                    createRefreshRecord(client, uid, scope, familyId), refreshTtl);
            stringRedisTemplate.opsForSet().add(
                    RedisKeyUtil.uidOauth(uid), OAuthTokenIndex.REFRESH_MEMBER_PREFIX + refreshToken);
            // 家族索引登记首发的 access 与 refresh，使重放判定后能整族吊销
            index.addFamilyMember(familyId, OAuthTokenIndex.REFRESH_MEMBER_PREFIX + refreshToken, refreshTtl);
            index.addFamilyMember(familyId, OAuthTokenIndex.ACCESS_MEMBER_PREFIX + accessToken, accessTtl);
            // 授权台账：持久化查询与审计，失败不阻断签发
            recordGrant(client, uid, scope, refreshToken, refreshTtl, familyId);
        }

        // 3. 低频触发反向索引清理，控制 Set 体积；失败不影响本次签发结果
        index.cleanupExpiredMembers(uid);
        return buildTokenResponse(accessToken, refreshToken, accessTtl, scope);
    }

    /** 将 Redis JSON 中的数字字段安全转换为 uid。 */
    private Long numberToLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    /** 将 Redis JSON 中的文本字段安全转换为字符串。 */
    private String stringValue(Object value) {
        return value instanceof String text ? text : null;
    }

    private Map<String, Object> createAccessRecord(OAuthClient client, Long uid, String scope) {
        Map<String, Object> record = new HashMap<>();
        record.put("uid", uid);
        record.put("clientId", client.getId());
        record.put("scope", scope);
        return record;
    }

    private Map<String, Object> createRefreshRecord(OAuthClient client, Long uid, String scope, String familyId) {
        Map<String, Object> record = createAccessRecord(client, uid, scope);
        if (StringUtils.hasText(familyId)) {
            record.put("familyId", familyId);
        }
        return record;
    }

    /**
     * 判断客户端是否开启 refresh_token 轮转
     *
     * @param client 客户端实体
     * @return 是否开启
     */
    private boolean isRefreshRotationEnabled(OAuthClient client) {
        return client.getRotateRefreshToken() != null && client.getRotateRefreshToken() == 1;
    }

    /**
     * 解析 refresh 记录中的令牌家族标识，历史记录（本次改造前签发）没有该字段时现场生成
     *
     * @param rawRecord refresh 记录原始 JSON
     * @return 令牌家族标识
     */
    private String resolveFamilyId(String rawRecord) {
        Object familyId = records.decode(rawRecord).get("familyId");
        if (familyId instanceof String value && StringUtils.hasText(value)) {
            return value;
        }
        return OAuthUtil.generateToken();
    }

    /**
     * 构造轮转墓碑内容：记录凭证归属与轮转时刻，供后续识别旧凭证被重放
     *
     * @param clientId 客户端 ID
     * @param uid      用户 uid
     * @param familyId 令牌家族标识
     * @return 墓碑字段 Map
     */
    private Map<String, Object> createRotationTombstone(String clientId, Long uid, String familyId) {
        Map<String, Object> tombstone = new HashMap<>();
        tombstone.put("familyId", familyId);
        tombstone.put("clientId", clientId);
        tombstone.put("uid", uid);
        // 秒级时间戳：宽限期判定只需秒级精度，且便于脚本内直接比较
        tombstone.put("rotatedAt", System.currentTimeMillis() / 1000);
        return tombstone;
    }

    /**
     * 轮转后同步授权台账：把授权行的令牌摘要替换为新 refresh_token 的摘要并补写家族标识
     *
     * <p>授权行沿用同一条记录（授权时间与到期时间不变），因此刷新不会让「我的授权」列表
     * 新增条目，也不会延长授权。台账更新失败不阻断刷新（Redis 已完成轮转），只记录告警。</p>
     *
     * @param oldRefreshToken 轮转前的 refresh_token 明文
     * @param newRefreshToken 轮转后的 refresh_token 明文
     * @param familyId        令牌家族标识
     */
    private void rotateGrantTokenHash(String oldRefreshToken, String newRefreshToken, String familyId) {
        try {
            oauthGrantMapper.rotateTokenHash(SignUtil.sha256(oldRefreshToken), SignUtil.sha256(newRefreshToken), familyId);
        } catch (Exception e) {
            LogUtil.warn(OAuthTokenServiceImpl.class, "[OAuth] 轮转同步授权台账失败: familyId={}", familyId, e);
        }
    }

    /**
     * 读取客户端覆盖值或全局默认 access token TTL
     *
     * @param client 客户端实体
     * @return 有效期（秒）：客户端未单独配置时回退全局默认值
     */
    private long resolveAccessTokenTtl(OAuthClient client) {
        return client.getAccessTokenTtl() != null ? client.getAccessTokenTtl() : oauthProperties.getAccessTokenTtlSeconds();
    }

    /**
     * 读取客户端覆盖值或全局默认 refresh token TTL
     *
     * @param client 客户端实体
     * @return 有效期（秒）：客户端未单独配置时回退全局默认值
     */
    private long resolveRefreshTokenTtl(OAuthClient client) {
        return client.getRefreshTokenTtl() != null ? client.getRefreshTokenTtl() : oauthProperties.getRefreshTokenTtlSeconds();
    }

    /**
     * 组装 OAuth 标准字段响应；refreshToken/scope 传 null 时序列化省略（刷新场景仅返回新 access_token）
     *
     * @param accessToken  access_token 明文
     * @param refreshToken refresh_token 明文（刷新场景传 null）
     * @param accessTtl    access_token 有效期（秒）
     * @param scope        授权范围（刷新场景传 null）
     * @return 令牌响应对象
     */
    private OAuthTokenVO buildTokenResponse(String accessToken, String refreshToken, long accessTtl, String scope) {
        OAuthTokenVO vo = new OAuthTokenVO();
        vo.setAccessToken(accessToken);
        vo.setTokenType("Bearer");
        vo.setExpiresIn(accessTtl);
        vo.setRefreshToken(refreshToken);
        vo.setScope(scope);
        return vo;
    }

    /** 已注销账户不能借助尚未过期的授权码、票据或并发残留凭证重新签发令牌。 */
    private void requireExistingUser(Long uid) {
        if (uid == null || userInfoMapper.selectById(uid) == null) {
            throw new BusinessException(ResultCode.OAUTH_TOKEN_INVALID);
        }
    }

    @Override
    public void requireDirectAuthEnabledClient(String clientId) {
        clients.requireDirectClient(clientId);
    }

    @Override
    public String resolveSelfIssuedScope(String requestedScope) {
        return permissions.resolveSelfIssuedScope(requestedScope);
    }
}
