package com.orange.service.impl;

import com.orange.common.enums.OAuthClientAuthMethod;
import com.orange.common.enums.OAuthScope;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.LogUtil;
import com.orange.entity.po.OAuthClient;
import com.orange.entity.po.OAuthUserScope;
import com.orange.entity.vo.oauth.ConsentInfoVO;
import com.orange.entity.vo.oauth.OAuthUserScopeVO;
import com.orange.entity.vo.oauth.ScopeItemVO;
import com.orange.mapper.oauth.OAuthGrantMapper;
import com.orange.mapper.oauth.OAuthUserScopeMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 客户端登记范围、用户自定义授权和 PAT 可选范围的计算与同步。 */
final class OAuthScopes {
    private static final Set<String> SELECTABLE = Collections.unmodifiableSet(
            new LinkedHashSet<>(OAuthScope.selectable().stream().map(OAuthScope::getCode).toList()));

    private final OAuthClientPolicy clients;
    private final OAuthUserScopeMapper oauthUserScopeMapper;
    private final OAuthGrantMapper oauthGrantMapper;
    private final OAuthTokenIndex index;

    OAuthScopes(OAuthClientPolicy clients, OAuthUserScopeMapper oauthUserScopeMapper,
                OAuthGrantMapper oauthGrantMapper, OAuthTokenIndex index) {
        this.clients = clients;
        this.oauthUserScopeMapper = oauthUserScopeMapper;
        this.oauthGrantMapper = oauthGrantMapper;
        this.index = index;
    }

    OAuthUserScopeVO getUserScopeInfo(Long uid, String clientId) {
        OAuthClient client = clients.requireEnabledClient(clientId);
        OAuthUserScopeVO vo = new OAuthUserScopeVO();
        vo.setClientId(client.getId());
        vo.setClientName(client.getClientName());
        vo.setGrantedScopes(toScopeItems(currentGrantedScopes(uid, client)));
        vo.setSelectableScopes(toScopeItems(SELECTABLE));
        return vo;
    }

    /**
     * 为用户追加对某应用的授权权限（只增不减）
     *
     * @param uid      用户 uid
     * @param clientId 应用客户端 ID
     * @param scopes   本次要追加的权限标识集合（非空，必须是系统可授予的权限）
     */
    void grantUserScopes(Long uid, String clientId, List<String> scopes) {
        OAuthClient client = clients.requireEnabledClient(clientId);
        Set<String> requested = normalizeRequestedScopes(scopes);
        requireSelectableScopes(requested);
        // 基线取当前已授予范围（未自定义过时为应用登记范围），因此追加是一次并集，
        // 不会因为用户只提交新增项而把原有权限意外收窄
        Set<String> merged = new LinkedHashSet<>(currentGrantedScopes(uid, client));
        merged.addAll(requested);
        saveUserScopes(uid, clientId, merged);
        LogUtil.debug(OAuthScopes.class, "[OAuth] 追加应用授权范围: uid={}, clientId={}, scopes={}",
                uid, clientId, String.join(",", merged));
    }

    /**
     * 取消用户对某应用的已授权权限（只减不增）
     *
     * @param uid      用户 uid
     * @param clientId 应用客户端 ID
     * @param scopes   本次要取消的权限标识集合（非空；未授予的项会被忽略，便于重试幂等）
     */
    void revokeUserScopes(Long uid, String clientId, List<String> scopes) {
        OAuthClient client = clients.requireEnabledClient(clientId);
        Set<String> requested = normalizeRequestedScopes(scopes);
        requireSelectableScopes(requested);
        Set<String> remaining = new LinkedHashSet<>(currentGrantedScopes(uid, client));
        remaining.removeAll(requested);
        if (remaining.isEmpty()) {
            // 剩余为空意味着该应用不再有任何权限，令牌也就失去意义，应改走整体撤销授权
            throw new BusinessException(ResultCode.PARAM_ERROR, "至少保留一项权限；如需全部取消请撤销该应用授权");
        }
        saveUserScopes(uid, clientId, remaining);
        LogUtil.debug(OAuthScopes.class, "[OAuth] 取消应用授权范围: uid={}, clientId={}, scopes={}",
                uid, clientId, String.join(",", remaining));
    }

    void populateConsent(ConsentInfoVO vo, String displayedScope, String requestedScope) {
        if (requestedScope != null) {
            vo.setRequestedScopes(toScopeItems(splitScopes(requestedScope)));
        }
        vo.setScopes(toScopeItems(splitScopes(displayedScope)));
        vo.setGrantedScopes(toScopeItems(loadCustomScopes(vo.getUid(), vo.getClientId())));
        vo.setSelectableScopes(toScopeItems(SELECTABLE));
    }

    /** 先核验展示过的权限，确认单原子消费成功后才允许保存用户的新选择。 */
    record ConsentGrant(String scope, Set<String> changedScopes) {}

    ConsentGrant resolveConsent(OAuthClient client, Long uid, String requestedScope, String initialScope,
                                List<String> scopes) {
        Set<String> initial = splitScopes(initialScope);
        Set<String> selected = null;
        if (scopes != null) {
            selected = normalizeRequestedScopes(scopes);
            requireSelectableScopes(selected);
        }
        // 用户调整勾选时也须核对快照，避免旧确认单覆盖其他设备刚保存的偏好。
        String defaultScope = requestedScope == null ? null : normalizeScope(client, null);
        String granted = applyCustomGrantScope(client.getId(), uid, defaultScope);
        if (granted == null) {
            // 旧确认单只有展示范围。没有当前自定义权限时，重新校验该范围。
            granted = normalizeScope(client, initialScope);
        }
        if (!initial.equals(splitScopes(granted))) {
            throw new BusinessException(ResultCode.OAUTH_CONSENT_INVALID);
        }
        if (selected != null && !selected.equals(initial)) {
            return new ConsentGrant(String.join(",", selected), selected);
        }
        return new ConsentGrant(granted, null);
    }

    /** 校验客户端申请范围后，以用户已经保存的自定义范围为准。 */
    String resolveGrantScope(OAuthClient client, String requestedScope, Long uid) {
        String normalized = normalizeScope(client, requestedScope);
        return applyCustomGrantScope(client.getId(), uid, normalized);
    }

    String applyCustomGrantScope(String clientId, Long uid, String normalized) {
        Set<String> custom = loadCustomScopes(uid, clientId);
        return custom.isEmpty() ? normalized : String.join(",", custom);
    }

    private Set<String> loadCustomScopes(Long uid, String clientId) {
        if (uid == null || !StringUtils.hasText(clientId)) {
            return Collections.emptySet();
        }
        OAuthUserScope record = oauthUserScopeMapper.selectByUidAndClient(uid, clientId);
        if (record == null) {
            return Collections.emptySet();
        }
        // 存量自定义授权未完成迁移时拒绝签发，不能将其过滤为空后回退到客户端默认权限。
        Set<String> custom = splitScopes(record.getScopes());
        if (custom.isEmpty()) {
            throw new BusinessException(ResultCode.OAUTH_SCOPE_INVALID, "自定义授权范围为空");
        }
        requireSelectableScopes(custom);
        return custom;
    }

    /**
     * 计算用户对某应用当前已授予的权限集合
     *
     * <p>未自定义过时返回应用登记范围，并以登记范围作为「追加/取消」的基线，
     * 保证用户首次操作不会因为基线为空而意外丢失原有权限。</p>
     *
     * @param uid    用户 uid
     * @param client 应用实体
     * @return 当前已授予的权限集合
     */
    private Set<String> currentGrantedScopes(Long uid, OAuthClient client) {
        Set<String> custom = loadCustomScopes(uid, client.getId());
        return custom.isEmpty() ? registeredScopeCodes(client) : custom;
    }

    private Set<String> registeredScopeCodes(OAuthClient client) {
        Set<String> codes = splitScopes(client.getScopes());
        codes.retainAll(SELECTABLE);
        return codes;
    }

    private void requireSelectableScopes(Set<String> requested) {
        if (!SELECTABLE.containsAll(requested)) {
            throw new BusinessException(ResultCode.OAUTH_SCOPE_INVALID, "存在系统不支持的授权范围");
        }
    }

    /**
     * 归一化权限入参：去空白、去重，并保证结果非空
     *
     * @param scopes 权限标识列表
     * @return 归一化后的有序权限集合
     */
    private Set<String> normalizeRequestedScopes(List<String> scopes) {
        Set<String> requested = normalizedCodes(scopes == null ? List.of() : scopes);
        if (requested.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "授权范围不能为空");
        }
        return requested;
    }

    /**
     * 英文逗号串切分为有序去重集合（忽略空白项）
     *
     * @param scopeText 权限范围串（可空）
     * @return 权限标识集合
     */
    private Set<String> splitScopes(String scopeText) {
        return normalizedCodes(scopeText == null ? List.of() : Arrays.asList(scopeText.split(",")));
    }

    private Set<String> normalizedCodes(List<String> values) {
        Set<String> scopes = new LinkedHashSet<>();
        for (String item : values) {
            if (StringUtils.hasText(item)) {
                scopes.add(item.trim());
            }
        }
        return scopes;
    }

    /** 存量 OAuth 凭证按各自的失效码处理，新申请的无效权限仍返回 90003。 */
    static String requireStoredScope(String scope, ResultCode invalidCredential) {
        if (!StringUtils.hasText(scope) || Arrays.stream(scope.split(",", -1))
                .anyMatch(value -> OAuthScope.findByCode(value.trim()).isEmpty())) {
            throw new BusinessException(invalidCredential);
        }
        return scope;
    }

    String resolveSelfIssuedScope(String requestedScope) {
        Set<String> scopes = splitScopes(requestedScope);
        if (scopes.isEmpty()) {
            throw new BusinessException(ResultCode.OAUTH_SCOPE_INVALID, "scope 至少须指定一个权限");
        }
        requireSelectableScopes(scopes);
        return String.join(",", scopes);
    }

    /** PAT 只能从已有权限中选择，未指定时按枚举顺序列出所有可覆盖的权限。 */
    String resolveSelfIssuedScopeWithin(String heldScope, String requestedScope) {
        if (StringUtils.hasText(requestedScope)) {
            String narrowed = narrowScope(heldScope, requestedScope);
            requireSelectableScopes(splitScopes(narrowed));
            return narrowed;
        }
        Set<String> held = splitScopes(heldScope);
        List<String> granted = new ArrayList<>();
        for (String code : SELECTABLE) {
            OAuthScope target = OAuthScope.findByCode(code).orElse(null);
            if (target != null && held.stream().anyMatch(value -> OAuthScope.covers(value, target))) {
                granted.add(code);
            }
        }
        if (granted.isEmpty()) {
            throw new BusinessException(ResultCode.OAUTH_SCOPE_INVALID,
                    "凭证未授予任何可自助签发的权限");
        }
        return String.join(",", granted);
    }

    private String narrowScope(String heldScope, String requestedScope) {
        Set<String> requested = splitScopes(requestedScope);
        if (requested.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "scope 不能为空");
        }
        // 逐项校验：必须是系统已知标识，避免任意字符串被写进令牌
        for (String code : requested) {
            if (OAuthScope.findByCode(code).isEmpty()) {
                throw new BusinessException(ResultCode.OAUTH_SCOPE_INVALID, "存在系统不支持的授权范围: " + code);
            }
        }
        // 逐项校验覆盖关系：凭证的任一已授予范围能覆盖所需范围即可（精确匹配或 all）
        Set<String> held = splitScopes(heldScope);
        for (String code : requested) {
            OAuthScope required = OAuthScope.findByCode(code).orElseThrow();
            boolean covered = held.stream().anyMatch(value -> OAuthScope.covers(value, required));
            if (!covered) {
                throw new BusinessException(ResultCode.OAUTH_SCOPE_INVALID, "scope 不能超出凭证已有权限");
            }
        }
        return String.join(",", requested);
    }

    private String describeScope(String scope) {
        return OAuthScope.findByCode(scope)
                .map(OAuthScope::getDescription)
                .orElse(scope);
    }

    private List<ScopeItemVO> toScopeItems(Set<String> scopeCodes) {
        List<ScopeItemVO> items = new ArrayList<>(scopeCodes.size());
        for (String code : scopeCodes) {
            items.add(new ScopeItemVO(code, describeScope(code)));
        }
        return items;
    }

    void saveUserScopes(Long uid, String clientId, Set<String> scopes) {
        if (scopes.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "授权范围不能为空");
        }
        String joined = String.join(",", scopes);
        // upsert 依赖 uk_uid_client 唯一键，避免「先查再写」在并发提交下产生两行
        oauthUserScopeMapper.upsert(uid, clientId, joined);
        // 同步已签发令牌：调整后应立即生效，而不是等令牌自然过期或用户重新授权
        index.syncScopes(uid, clientId, joined);
        // 同步授权台账：台账是「我的授权」列表的数据来源，否则列表仍展示调整前的范围
        oauthGrantMapper.updateScopeByUidAndClient(uid, clientId, joined);
    }

    /** 客户端登记项严格校验，明确申请的 scope 保留其原始顺序与格式。 */
    String normalizeScope(OAuthClient client, String scope) {
        Set<String> allowed = new LinkedHashSet<>(Arrays.asList(client.getScopes().split(",", -1)));
        if (allowed.stream().anyMatch(value -> OAuthScope.findByCode(value).isEmpty())) {
            throw new BusinessException(ResultCode.OAUTH_SCOPE_INVALID, "客户端存在不支持的授权范围");
        }
        boolean hasAll = allowed.contains(OAuthScope.ALL.getCode());
        if (hasAll && !OAuthClientAuthMethod.CLIENT_SECRET_POST.matches(client.getAuthMethods())) {
            throw new BusinessException(ResultCode.OAUTH_SCOPE_INVALID, "all 仅限机密客户端使用");
        }
        if (!StringUtils.hasText(scope)) {
            return hasAll ? OAuthScope.ALL.getCode() : String.join(",", allowed);
        }
        if (hasAll) {
            allowed.addAll(SELECTABLE);
        }
        for (String s : scope.split(",", -1)) {
            String value = s.trim();
            if (OAuthScope.findByCode(value).isEmpty() || !allowed.contains(value)) {
                throw new BusinessException(ResultCode.OAUTH_SCOPE_INVALID, "scope 不在授权范围内: " + value);
            }
        }
        return scope;
    }
}
