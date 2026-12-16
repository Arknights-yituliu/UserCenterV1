package com.orange.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.enums.AkAccountSource;
import com.orange.common.enums.OAuthScope;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.LogUtil;
import com.orange.common.util.PatUtil;
import com.orange.entity.dto.pat.PatIssueByRefreshRequest;
import com.orange.entity.dto.pat.PatIssueRequest;
import com.orange.entity.dto.pat.PatPayload;
import com.orange.entity.po.TlcPat;
import com.orange.entity.vo.pat.PatIssueVO;
import com.orange.entity.vo.pat.PatVO;
import com.orange.mapper.pat.TlcPatMapper;
import com.orange.service.OAuthTokenService;
import com.orange.service.PatPrincipal;
import com.orange.service.PatService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 个人访问令牌服务实现
 *
 * <p>管理面：用户自助签发 / 应用侧凭 refresh_token 签发 / 列表 / 撤销 / 全撤销 +
 * 应用视角列表与吊销；消费面：
 * {@link #resolve(String)} 供 {@code /pat/**} 拦截器解析凭证。两条链路都不写 Redis、
 * 不改 OAuth 认证分派——存量 access_token 与 {@code tcl:oauth:*} 键零影响。</p>
 *
 * <p><strong>全链路明文（业务取舍）</strong>：签发与迁移都把令牌明文原样写入 {@code tlc_pat.token}，
 * 校验与应用侧吊销按明文精确匹配，列表接口回传明文。日志只记 id/uid/name 等元数据，
 * 严禁把令牌明文写入日志、异常与监控上报。</p>
 *
 * @author UserCenter
 */
@Service
public class PatServiceImpl implements PatService {

    /** 有效期上限：与直签 access_token 同口径（10 年零 1 个月），避免「无限期」与 plusSeconds 溢出 */
    private static final long MAX_TTL_SECONDS = (365L * 10 + 31) * 24 * 60 * 60;

    /** payload 序列化后的最大字节数 */
    private static final int MAX_PAYLOAD_BYTES = 4096;

    /** name 最大长度（与 tlc_pat.name 列宽一致） */
    private static final int NAME_MAX_LENGTH = 50;

    private final TlcPatMapper tlcPatMapper;

    private final OAuthTokenService oauthTokenService;

    private final ObjectMapper objectMapper;

    /**
     * 构造器注入依赖
     *
     * @param tlcPatMapper       PAT Mapper
     * @param oauthTokenService  OAuth 令牌服务（复用权限收敛与应用侧直连准入校验）
     * @param objectMapper       JSON 序列化器（payload 存取）
     */
    public PatServiceImpl(TlcPatMapper tlcPatMapper, OAuthTokenService oauthTokenService,
                          ObjectMapper objectMapper) {
        this.tlcPatMapper = tlcPatMapper;
        this.oauthTokenService = oauthTokenService;
        this.objectMapper = objectMapper;
    }

    /**
     * 签发一枚 PAT：校验参数与权限、生成明文并原样落库
     *
     * @param uid     登录用户 uid
     * @param request 签发参数
     * @return 含明文令牌的签发结果
     */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public PatIssueVO issue(Long uid, PatIssueRequest request) {
        Long userId = requireUid(uid);
        String name = validateName(request == null ? null : request.getName());
        long expiresIn = validateExpiresIn(request == null ? null : request.getExpiresIn());
        String clientId = resolveClientId(request == null ? null : request.getClientId());
        String scope = oauthTokenService.resolveSelfIssuedScope(request == null ? null : request.getScope());
        PatIssueVO vo = issueToken(userId, clientId, name, expiresIn, scope,
                request == null ? null : request.getPayload());
        LogUtil.debug(PatServiceImpl.class, "[PAT] 签发: uid={}, name={}, expiresIn={}s", userId, name, expiresIn);
        return vo;
    }

    /**
     * 应用侧凭 refresh_token 签发一枚 PAT：校验凭证与准入后按凭证归属落库
     *
     * <p>refresh_token 只作凭证，不消费、不轮转；uid/client_id 全部取自凭证记录，杜绝跨应用冒签。
     * 准入与 {@code /oauth2/pat/list}、{@code /oauth2/pat/revoke} 对齐（{@code direct_auth_enabled=1}），
     * 权限上限与用户侧一致，为系统可自助范围；refresh_token 用于确认用户与直连应用身份。
     * 日志只记元数据，绝不落令牌明文。</p>
     *
     * @param request 签发参数（含 refresh_token）
     * @return 含明文令牌的签发结果
     */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public PatIssueVO issueByRefreshToken(PatIssueByRefreshRequest request) {
        if (request == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "请求参数不能为空");
        }
        OAuthTokenService.RefreshTokenPrincipal principal =
                oauthTokenService.resolveRefreshToken(request.getRefreshToken());
        requireDirectAuthUser(principal.getUid(), principal.getClientId());
        String name = validateName(request.getName());
        long expiresIn = validateExpiresIn(request.getExpiresIn());
        String scope = oauthTokenService.resolveSelfIssuedScope(request.getScope());
        PatIssueVO vo = issueToken(principal.getUid(), principal.getClientId(),
                name, expiresIn, scope, request.getPayload());
        LogUtil.debug(PatServiceImpl.class,
                "[PAT] 应用侧签发: uid={}, clientId={}, name={}, expiresIn={}s",
                principal.getUid(), principal.getClientId(), name, expiresIn);
        return vo;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PatIssueVO reset(Long uid, Long id) {
        Long userId = requireUid(uid);
        if (id == null || id <= 0) {
            throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "请提供有效的 PAT id");
        }
        lockOwner(userId);
        TlcPat original = tlcPatMapper.lockForReset(userId, id);
        if (original == null || !original.getExpireTime().isAfter(LocalDateTime.now())) {
            throw new BusinessException(ResultCode.PAT_RESET_INVALID);
        }
        if (tlcPatMapper.deleteById(id) != 1) {
            throw new BusinessException(ResultCode.PAT_RESET_INVALID);
        }
        // 一对一替换不增加名额，保留历史 payload 中当前 DTO 未定义的字段。
        original.setId(null);
        return insertToken(original, parsePayload(original.getPayload()));
    }

    /**
     * 列出当前用户的全部 PAT（含已过期记录、含令牌明文，过期与否由 {@code expiresInSeconds} 体现）
     *
     * @param uid 用户 uid
     * @return 按签发时间倒序的令牌列表
     */
    @Override
    public List<PatVO> list(Long uid) {
        Long userId = requireUid(uid);
        List<TlcPat> rows = tlcPatMapper.selectList(Wrappers.<TlcPat>lambdaQuery()
                .eq(TlcPat::getUid, userId)
                .orderByDesc(TlcPat::getCreateTime)
                .orderByDesc(TlcPat::getId));
        return toVOList(rows);
    }

    /**
     * 按 id 撤销本人名下的一条 PAT（删除行，幂等）
     *
     * @param uid 用户 uid
     * @param id  令牌记录主键
     */
    @Override
    public void revoke(Long uid, Long id) {
        Long userId = requireUid(uid);
        if (id == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "id 不能为空");
        }
        int deleted = tlcPatMapper.delete(Wrappers.<TlcPat>lambdaQuery()
                .eq(TlcPat::getId, id)
                .eq(TlcPat::getUid, userId));
        LogUtil.debug(PatServiceImpl.class, "[PAT] 撤销: uid={}, id={}, deleted={}", userId, id, deleted);
    }

    /**
     * 作废本人名下全部 PAT：按 uid 删行
     *
     * @param uid 用户 uid
     */
    @Override
    public void revokeAllByUid(Long uid) {
        Long userId = requireUid(uid);
        int deleted = tlcPatMapper.delete(Wrappers.<TlcPat>lambdaQuery().eq(TlcPat::getUid, userId));
        LogUtil.debug(PatServiceImpl.class, "[PAT] 全撤销: uid={}, deleted={}", userId, deleted);
    }

    /**
     * 直连应用查询当前用户的全部 PAT（跨应用）
     *
     * @param uid      用户 uid（由 access_token 解析得出）
     * @param clientId 调用方应用 ID
     * @return 令牌列表（含明文）
     */
    @Override
    public List<PatVO> listByClient(Long uid, String clientId) {
        requireDirectAuthUser(uid, clientId);
        return list(uid);
    }

    /** 直连应用按 id 撤销当前用户的一条 PAT，复用用户侧的归属校验与幂等语义。 */
    @Override
    public void revokeByClientId(Long uid, String clientId, Long id) {
        requireDirectAuthUser(uid, clientId);
        revoke(uid, id);
    }

    /** 直连应用撤销当前用户的全部 PAT（跨应用）。 */
    @Override
    public void revokeAllByClient(Long uid, String clientId) {
        requireDirectAuthUser(uid, clientId);
        revokeAllByUid(uid);
    }

    /**
     * 直连应用按明文吊销当前用户的一条 PAT（跨应用）
     *
     * <p>入参 token 由入口层（控制器 / {@code RequestUtil}）完成归一化，本方法只做
     * 精确匹配，不再自行 trim，避免同一份凭证在不同层被重复归一化。</p>
     *
     * @param uid      用户 uid（由 access_token 解析得出）
     * @param clientId 调用方应用 ID
     * @param token    PAT 明文（已归一化）
     */
    @Override
    public void revokeByClient(Long uid, String clientId, String token) {
        if (!StringUtils.hasText(token)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "token 不能为空");
        }
        requireDirectAuthUser(uid, clientId);
        int deleted = tlcPatMapper.delete(Wrappers.<TlcPat>lambdaQuery()
                .eq(TlcPat::getToken, token)
                .eq(TlcPat::getUid, uid));
        LogUtil.debug(PatServiceImpl.class, "[PAT] 应用侧吊销: uid={}, clientId={}, deleted={}",
                uid, clientId, deleted);
    }

    /**
     * 校验 PAT 明文并解析出令牌主体（消费端 {@code /pat/**} 使用）
     *
     * <p>两代令牌都按明文精确查库：带 {@code tlc_pat_} 前缀的新令牌与不带前缀的 64 位 hex
     * 旧令牌（由 {@code oauth_custom_token} 迁移而来），后者没有 payload 约定，主体里 {@code prefixed=false}。
     * 其余格式直接返回 null，不产生数据库查询；命中明文且未过期才返回主体，过期与不存在不作区分。
     * 库列用 {@code utf8mb4_bin}，大小写不会被折叠。</p>
     *
     * <p>入参由 {@code RequestUtil.resolveToken} 完成归一化（剥离 Bearer 前缀与首尾空白），
     * 本方法只做精确匹配，不重复 trim。</p>
     *
     * @param raw 明文令牌（已归一化）
     * @return 令牌主体；格式不符、未命中或已过期时返回 null
     */
    @Override
    public PatPrincipal resolve(String raw) {
        boolean prefixed = PatUtil.isPat(raw);
        if (!prefixed && !PatUtil.isLegacyToken(raw)) {
            return null;
        }
        TlcPat row = tlcPatMapper.selectOne(Wrappers.<TlcPat>lambdaQuery()
                .eq(TlcPat::getToken, raw)
                .gt(TlcPat::getExpireTime, LocalDateTime.now()));
        if (row == null) {
            return null;
        }
        return new PatPrincipal(row.getUid(), row.getClientId(), row.getScope(),
                parseStoredPayload(row.getPayload()), prefixed);
    }

    private void lockOwner(Long uid) {
        if (tlcPatMapper.lockOwner(uid) == null) {
            throw new BusinessException(ResultCode.USER_NOT_FOUND);
        }
    }

    @Override
    @Transactional
    public void revokeEfProfile(Long uid, String roleId, String serverId) {
        Long owner = requireUid(uid);
        lockOwner(owner);
        GameTarget target = new GameTarget(roleId, serverId);
        var candidates = tlcPatMapper.selectList(Wrappers.<TlcPat>lambdaQuery()
                .select(TlcPat::getId, TlcPat::getScope, TlcPat::getPayload)
                .eq(TlcPat::getUid, owner)
                .in(TlcPat::getScope, OAuthScope.EF_DATA_READ.getCode(), OAuthScope.EF_DATA_WRITE.getCode())
                .isNotNull(TlcPat::getPayload));
        for (TlcPat candidate : candidates) {
            if (target.equals(GameTarget.from(candidate.getScope(), parsePayload(candidate.getPayload())))) {
                revoke(owner, candidate.getId());
            }
        }
    }

    /** 使用与读取接口一致的档案身份。个人存档的完整 UID 已唯一，非 skland 来源均读个人存档。 */
    private record GameTarget(String gameUid, String qualifier) {
        static GameTarget from(String scope, PatPayload payload) {
            if (payload == null || !StringUtils.hasText(payload.getGameUid())) {
                return null;
            }
            String gameUid = payload.getGameUid().trim();
            if (OAuthScope.AK_DATA_READ.getCode().equals(scope) || OAuthScope.AK_DATA_WRITE.getCode().equals(scope)) {
                return new GameTarget(gameUid, AkAccountSource.SKLAND.matches(payload.getSource())
                        ? AkAccountSource.SKLAND.getValue() : AkAccountSource.CUSTOM.getValue());
            }
            if (OAuthScope.EF_DATA_READ.getCode().equals(scope) || OAuthScope.EF_DATA_WRITE.getCode().equals(scope)) {
                return new GameTarget(gameUid, payload.getServerId() == null ? "" : payload.getServerId().trim());
            }
            return null;
        }
    }

    private PatIssueVO issueToken(Long uid, String clientId, String name, long expiresIn,
                                  String scope, PatPayload payload) {
        TlcPat pat = new TlcPat();
        pat.setUid(uid);
        pat.setClientId(clientId);
        pat.setName(name);
        pat.setScope(scope);
        pat.setExpiresIn(expiresIn);
        pat.setPayload(normalizePayload(payload));
        GameTarget target = GameTarget.from(scope, payload);
        if (target != null) {
            // 直连应用准入可能已查库。READ_COMMITTED 保证等到用户锁后能看到前一事务刚签发的记录。
            lockOwner(uid);
            List<TlcPat> candidates = tlcPatMapper.selectList(Wrappers.<TlcPat>lambdaQuery()
                    .select(TlcPat::getPayload)
                    .eq(TlcPat::getUid, uid).eq(TlcPat::getClientId, clientId).eq(TlcPat::getScope, scope)
                    .gt(TlcPat::getExpireTime, LocalDateTime.now()).isNotNull(TlcPat::getPayload));
            for (TlcPat candidate : candidates) {
                if (target.equals(GameTarget.from(scope, parsePayload(candidate.getPayload())))) {
                    throw new BusinessException(ResultCode.PAT_GAME_DUPLICATE);
                }
            }
        }
        return insertToken(pat, payload);
    }

    private PatIssueVO insertToken(TlcPat pat, PatPayload payload) {
        String token = PatUtil.generate();
        pat.setToken(token);
        pat.setTokenPrefix(PatUtil.displayPrefix(token));
        LocalDateTime issuedAt = LocalDateTime.now();
        pat.setCreateTime(issuedAt);
        pat.setExpireTime(issuedAt.plusSeconds(pat.getExpiresIn()));
        if (tlcPatMapper.insert(pat) != 1) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR);
        }

        PatIssueVO vo = new PatIssueVO();
        vo.setId(pat.getId());
        vo.setToken(token);
        vo.setTokenPrefix(pat.getTokenPrefix());
        vo.setName(pat.getName());
        vo.setClientId(pat.getClientId());
        vo.setScope(pat.getScope());
        vo.setExpiresIn(pat.getExpiresIn());
        vo.setExpireTime(pat.getExpireTime());
        vo.setPayload(pat.getPayload() == null ? null : payload);
        vo.setCreatedAt(pat.getCreateTime());
        return vo;
    }

    /**
     * 实体列表转视图对象（解析 payload、计算剩余秒数）
     *
     * @param rows 令牌实体列表
     * @return 视图对象列表
     */
    private List<PatVO> toVOList(List<TlcPat> rows) {
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        List<PatVO> result = new ArrayList<>(rows.size());
        LocalDateTime now = LocalDateTime.now();
        for (TlcPat row : rows) {
            PatVO vo = new PatVO();
            vo.setId(row.getId());
            vo.setClientId(row.getClientId());
            vo.setName(row.getName());
            vo.setToken(row.getToken());
            vo.setTokenPrefix(row.getTokenPrefix());
            vo.setScope(row.getScope());
            vo.setExpiresIn(row.getExpiresIn());
            vo.setExpireTime(row.getExpireTime());
            vo.setPayload(parsePayload(row.getPayload()));
            vo.setLastUsedAt(row.getLastUsedAt());
            vo.setCreatedAt(row.getCreateTime());
            vo.setExpiresInSeconds(row.getExpireTime() == null
                    ? null
                    : Duration.between(now, row.getExpireTime()).getSeconds());
            result.add(vo);
        }
        return result;
    }

    /**
     * 把自定义 payload 实体序列化为待落库的 JSON 文本
     *
     * <p>实体类型已由 DTO 保证，无需再校验「是不是 JSON object」；全空对象（所有字段为 null）
     * 等价于不传 payload，落库为 {@code NULL}，与改造前 {@code {}} 的口径一致。
     * 序列化上限仍保留，避免单个字段写超长文本撑爆 {@code TEXT} 列。</p>
     *
     * @param payload 自定义 payload 对象（可空）
     * @return 待落库的 JSON 原文；无有效字段时返回 null
     */
    private String normalizePayload(PatPayload payload) {
        if (payload == null || payload.isEmpty()) {
            return null;
        }
        try {
            String json = objectMapper.writeValueAsString(payload);
            if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "payload 序列化后不能超过 4KB");
            }
            return json;
        } catch (JsonProcessingException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "payload 序列化失败");
        }
    }

    /**
     * 把库里的 JSON 文本转为自定义 payload 实体（解析失败按无 payload 处理）
     *
     * <p>{@link PatPayload} 带 {@code @JsonIgnoreProperties(ignoreUnknown = true)}：历史行里
     * 的任意自定义键、或更新版本写入的新键都会被静默忽略，本类已定义但 JSON 里缺失的字段
     * 保持 {@code null}。因此读到旧数据不会因字段对不上而报错，也不影响列表可用性。</p>
     *
     * @param json payload JSON 原文
     * @return 解析后的实体；空、全空或解析失败返回 null
     */
    private PatPayload parsePayload(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            PatPayload payload = objectMapper.readValue(json, PatPayload.class);
            return payload == null || payload.isEmpty() ? null : payload;
        } catch (JsonProcessingException e) {
            LogUtil.warn(PatServiceImpl.class, "[PAT] payload 解析失败，按空处理: {}", json, e);
            return null;
        }
    }

    /**
     * 解析消费端的 payload，保留数据库是否配置过 payload 的区别。
     *
     * @param json payload JSON 原文
     * @return 数据库列为 null 时返回 null，已配置但解析失败或无有效字段时返回空对象
     */
    private PatPayload parseStoredPayload(String json) {
        if (json == null) {
            return null;
        }
        PatPayload payload = parsePayload(json);
        return payload == null ? new PatPayload() : payload;
    }

    /**
     * 校验用户 uid
     *
     * @param uid 用户 uid
     * @return 非空 uid
     */
    private Long requireUid(Long uid) {
        if (uid == null) {
            throw new BusinessException(ResultCode.NOT_LOGIN);
        }
        return uid;
    }

    /** OAuth2 PAT 管理面统一准入：用户身份有效，调用应用已启用、已审批且开通直连认证。 */
    private void requireDirectAuthUser(Long uid, String clientId) {
        requireUid(uid);
        if (!StringUtils.hasText(clientId)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "缺少客户端标识");
        }
        oauthTokenService.requireDirectAuthEnabledClient(clientId);
    }

    /**
     * 校验名称：去空白、非空、不超列宽
     *
     * @param name 原始名称
     * @return 去空白后的名称
     */
    private String validateName(String name) {
        String trimmed = name == null ? null : name.trim();
        if (!StringUtils.hasText(trimmed)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "name 不能为空");
        }
        if (trimmed.length() > NAME_MAX_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "name 长度不能超过 " + NAME_MAX_LENGTH);
        }
        return trimmed;
    }

    /**
     * 校验有效期：必须为正且不超过上限
     *
     * @param expiresIn 有效期（秒）
     * @return 校验通过的有效期
     */
    private long validateExpiresIn(Long expiresIn) {
        if (expiresIn == null || expiresIn <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "expires_in 必须为大于 0 的秒数");
        }
        if (expiresIn > MAX_TTL_SECONDS) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "expires_in 不能超过 " + MAX_TTL_SECONDS + " 秒（10 年零 1 个月）");
        }
        return expiresIn;
    }

    /**
     * 校验目标客户端标识：PAT 只承载个人令牌，不接受其它 client_id
     *
     * @param requested 请求携带的 client_id（可空）
     * @return 归一化后的客户端标识
     */
    private String resolveClientId(String requested) {
        String trimmed = requested == null ? null : requested.trim();
        if (!StringUtils.hasText(trimmed)) {
            return PERSONAL_CLIENT_ID;
        }
        if (!PERSONAL_CLIENT_ID.equals(trimmed)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "PAT 仅支持个人令牌，client_id 固定为 " + PERSONAL_CLIENT_ID);
        }
        return PERSONAL_CLIENT_ID;
    }
}
