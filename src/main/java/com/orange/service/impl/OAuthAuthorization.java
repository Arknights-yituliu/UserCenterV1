package com.orange.service.impl;

import com.orange.common.config.OAuthProperties;
import com.orange.common.context.UserSessionResolver;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.OAuthUtil;
import com.orange.common.util.RedisKeyUtil;
import com.orange.common.util.RequestUtil;
import com.orange.common.util.SignUtil;
import com.orange.entity.dto.SessionInfo;
import com.orange.entity.dto.oauth.LoginTicketRequest;
import com.orange.entity.po.OAuthClient;
import com.orange.entity.vo.oauth.ConsentInfoVO;
import com.orange.entity.vo.oauth.LoginTicketVO;
import com.orange.service.OAuthTokenStore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.StringUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/** 从登录票据、授权跳转到确认单消费和授权码签发。 */
final class OAuthAuthorization {
    private final OAuthClientPolicy clients;
    private final OAuthScopes permissions;
    private final UserSessionResolver sessions;
    private final OAuthRecords records;
    private final StringRedisTemplate redis;
    private final OAuthTokenStore oauthTokenStore;
    private final OAuthProperties oauthProperties;

    OAuthAuthorization(OAuthClientPolicy clients, OAuthScopes permissions, UserSessionResolver sessions,
                       OAuthRecords records, StringRedisTemplate redis, OAuthTokenStore oauthTokenStore,
                       OAuthProperties oauthProperties) {
        this.clients = clients;
        this.permissions = permissions;
        this.sessions = sessions;
        this.records = records;
        this.redis = redis;
        this.oauthTokenStore = oauthTokenStore;
        this.oauthProperties = oauthProperties;
    }

    private Long sessionUid(HttpServletRequest request) {
        SessionInfo session = sessions.resolve(RequestUtil.resolveToken(request));
        return session == null ? null : session.getUid();
    }

    private String ticketBinding(LoginTicketRequest params) {
        return SignUtil.sha256(records.encode(params));
    }

    private Long consumeTicket(String ticket, LoginTicketRequest params) {
        Map<String, Object> record = records.get(RedisKeyUtil.oauthTicket(ticket));
        if (record == null || !ticketBinding(params).equals(record.get("binding"))
                || !(record.get("uid") instanceof Number uid)) {
            throw new BusinessException(ResultCode.OAUTH_TICKET_INVALID);
        }
        // 一次性占用标记：只有第一个请求能拿到 true，后续重放直接拒绝
        Boolean first = redis.opsForValue().setIfAbsent(
                RedisKeyUtil.oauthTicketUsed(ticket), "1", oauthProperties.getLoginTicketTtlSeconds(), TimeUnit.SECONDS);
        if (!Boolean.TRUE.equals(first)) {
            throw new BusinessException(ResultCode.OAUTH_TICKET_INVALID);
        }
        // 消费后删除票据数据，配合 used 标记实现双保险
        redis.delete(RedisKeyUtil.oauthTicket(ticket));
        return uid.longValue();
    }

    LoginTicketVO createLoginTicket(LoginTicketRequest params, HttpServletRequest request) {
        SessionInfo session = sessions.resolveForOAuth(RequestUtil.resolveToken(request));
        if (session == null) {
            throw new BusinessException(ResultCode.NOT_LOGIN);
        }
        Long uid = session.getUid();
        if (!"code".equals(params.responseType())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "response_type 仅支持 code");
        }
        OAuthClient client = clients.requireAuthorizationCodeClient(params.clientId(), params.redirectUri());
        clients.validatePkce(client, params.codeChallenge(), params.codeChallengeMethod());
        String ticket = OAuthUtil.generateToken();
        Map<String, Object> record = Map.of("uid", uid, "binding", ticketBinding(params));
        records.put(RedisKeyUtil.oauthTicket(ticket), record, oauthProperties.getLoginTicketTtlSeconds());
        LoginTicketVO vo = new LoginTicketVO();
        vo.setTicket(ticket);
        vo.setExpiresIn(oauthProperties.getLoginTicketTtlSeconds());
        boolean requiresConsent = Integer.valueOf(1).equals(client.getRequireAuthConsent());
        vo.setRequiresConsent(requiresConsent);
        if (!requiresConsent && session.isOauthTemporary()) {
            endTemporarySession(request, uid);
        }
        return vo;
    }

    private void endTemporarySession(HttpServletRequest request, Long uid) {
        String token = RequestUtil.resolveToken(request);
        redis.delete(RedisKeyUtil.token(token));
        redis.opsForSet().remove(RedisKeyUtil.uidSession(uid), token);
    }

    String buildAuthorizeRedirectUrl(String responseType, String clientId, String redirectUri, String scope,
                                     String state, String codeChallenge, String codeChallengeMethod,
                                     HttpServletRequest request) {
        // 1. 仅支持授权码模式（OAuth2 中唯一会返回临时 code 的流程）
        if (!"code".equals(responseType)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "response_type 仅支持 code");
        }
        // 2. 在跳转登录页前先验证客户端及授权能力，避免无效/未授权客户端也能进入登录流程。
        OAuthClient client = clients.requireAuthorizationCodeClient(clientId, redirectUri);
        // 仅 authorize 消费跨站票据。携带无效票据时不回退到其他会话。
        String ticket = RequestUtil.resolveLoginTicket(request);
        Long uid = StringUtils.hasText(ticket)
                ? consumeTicket(ticket, new LoginTicketRequest(responseType, clientId, redirectUri, scope,
                    state, codeChallenge, codeChallengeMethod))
                : sessionUid(request);
        if (uid == null) {
            return loginRedirect(request);
        }
        if (Integer.valueOf(1).equals(client.getRequireAuthConsent())) {
            if (!StringUtils.hasText(oauthProperties.getConsentPageUrl())) {
                throw new BusinessException(ResultCode.SYSTEM_ERROR, "客户端要求授权确认但未配置确认页地址 consent-page-url");
            }
            return buildConsentRedirectUrl(clientId, redirectUri, scope, state,
                    codeChallenge, codeChallengeMethod, uid);
        }
        String code = createAuthorizationCode(clientId, redirectUri, scope, codeChallenge, codeChallengeMethod, uid);
        return callback(redirectUri, "code=" + code, state);
    }

    private String loginRedirect(HttpServletRequest request) {
        String loginPageUrl = oauthProperties.getLoginPageUrl();
        if (!StringUtils.hasText(loginPageUrl)) {
            throw new BusinessException(ResultCode.NOT_LOGIN, "请在授权前先登录用户中心");
        }
        // 未登录：302 到 TCL 登录页，登录成功后携带 tcl_ticket（兼容 uc_ticket） 回跳当前 authorize 地址（走跨站登录票据）
        // 回跳地址拼入请求全部参数（GET query 与 POST form 统一处理），避免登录后丢失参数
        // TreeMap 对参数名排序，保证同一请求多次生成的回跳地址完全一致（便于排查与去重）
        Map<String, String[]> params = new TreeMap<>(request.getParameterMap());
        String publicUrl = oauthProperties.getPublicAuthorizeUrl();
        StringBuilder back = new StringBuilder(publicUrl != null ? publicUrl : request.getRequestURL().toString())
                .append('?');
        // 逐参数做 URL 编码，既防止特殊字符破坏 query 结构，也避免参数值注入到登录页地址
        for (Map.Entry<String, String[]> entry : params.entrySet()) {
            for (String value : entry.getValue()) {
                back.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                        .append('=').append(URLEncoder.encode(value, StandardCharsets.UTF_8)).append('&');
            }
        }
        // 去掉末尾多余的 '&'
        back.setLength(back.length() - 1);
        // 登录页地址自身可能已带 query，需要按情况选择 ? 或 & 拼接
        return loginPageUrl + (loginPageUrl.contains("?") ? "&" : "?")
                + "redirect=" + URLEncoder.encode(back.toString(), StandardCharsets.UTF_8);
    }

    private String callback(String redirectUri, String result, String state) {
        String url = redirectUri + (redirectUri.contains("?") ? "&" : "?") + result;
        return StringUtils.hasText(state) ? url + "&state=" + URLEncoder.encode(state, StandardCharsets.UTF_8) : url;
    }

    String createAuthorizationCode(String clientId, String redirectUri, String scope,
                                   String codeChallenge, String codeChallengeMethod, Long uid) {
        OAuthClient client = clients.requireAuthorizationCodeClient(clientId, redirectUri);
        String finalScope = permissions.resolveGrantScope(client, scope, uid);
        clients.validatePkce(client, codeChallenge, codeChallengeMethod);
        return storeAuthorizationCode(clientId, redirectUri, finalScope, codeChallenge, uid);
    }

    /** 保存已完成客户端、权限和 PKCE 校验的一次性授权码。 */
    private String storeAuthorizationCode(String clientId, String redirectUri, String finalScope,
                                          String codeChallenge, Long uid) {
        String code = OAuthUtil.generateToken();
        Map<String, Object> record = new HashMap<>();
        record.put("clientId", clientId);
        record.put("uid", uid);
        record.put("scope", finalScope);
        record.put("redirectUri", redirectUri);
        record.put("codeChallenge", codeChallenge);
        records.put(RedisKeyUtil.oauthCode(code), record, oauthProperties.getAuthorizationCodeTtlSeconds());
        return code;
    }

    String buildConsentRedirectUrl(String clientId, String redirectUri, String scope,
                                   String state, String codeChallenge, String codeChallengeMethod, Long uid) {
        OAuthClient client = clients.requireAuthorizationCodeClient(clientId, redirectUri);
        String requestedScope = permissions.normalizeScope(client, scope);
        String defaultScope = permissions.normalizeScope(client, null);
        String initialScope = permissions.applyCustomGrantScope(client.getId(), uid, defaultScope);
        clients.validatePkce(client, codeChallenge, codeChallengeMethod);
        String pendingId = OAuthUtil.generateToken();
        Map<String, Object> record = new HashMap<>();
        record.put("uid", uid);
        record.put("clientId", client.getId());
        record.put("redirectUri", redirectUri);
        record.put("requestedScope", requestedScope);
        record.put("scope", initialScope);
        // state / PKCE 字段统一用空串占位，避免反序列化时出现 null 分支
        record.put("state", state == null ? "" : state);
        record.put("codeChallenge", codeChallenge == null ? "" : codeChallenge);
        record.put("codeChallengeMethod", codeChallengeMethod == null ? "" : codeChallengeMethod);
        records.put(RedisKeyUtil.oauthConsent(pendingId), record, oauthProperties.getConsentTtlSeconds());
        // 5. 跳转确认页并携带确认单 ID
        String consentPageUrl = oauthProperties.getConsentPageUrl();
        return consentPageUrl + (consentPageUrl.contains("?") ? "&" : "?") + "pending_id=" + pendingId;
    }

    private record PendingConsent(String raw, Map<String, Object> record, Long uid, boolean temporary) {}

    private PendingConsent loadConsent(String pendingId, HttpServletRequest request) {
        String rawRecord = redis.opsForValue().get(RedisKeyUtil.oauthConsent(pendingId));
        if (rawRecord == null) {
            throw new BusinessException(ResultCode.OAUTH_CONSENT_INVALID);
        }
        Map<String, Object> record = records.decode(rawRecord);
        SessionInfo session = sessions.resolveForOAuth(RequestUtil.resolveToken(request));
        if (session == null || !session.getUid().equals(((Number) record.get("uid")).longValue())) {
            throw new BusinessException(ResultCode.NOT_LOGIN, "请以发起授权的账号确认");
        }
        OAuthScopes.requireStoredScope((String) record.get("scope"), ResultCode.OAUTH_CONSENT_INVALID);
        if (record.get("requestedScope") instanceof String requested) {
            OAuthScopes.requireStoredScope(requested, ResultCode.OAUTH_CONSENT_INVALID);
        }
        return new PendingConsent(rawRecord, record, session.getUid(), session.isOauthTemporary());
    }

    ConsentInfoVO getConsentInfo(String pendingId, HttpServletRequest request) {
        PendingConsent pending = loadConsent(pendingId, request);
        Map<String, Object> record = pending.record();
        OAuthClient client = clients.getClient((String) record.get("clientId"));
        ConsentInfoVO vo = new ConsentInfoVO();
        vo.setUid(pending.uid());
        vo.setClientId(client.getId());
        vo.setClientName(client.getClientName());
        vo.setRedirectUri((String) record.get("redirectUri"));
        permissions.populateConsent(vo, (String) record.get("scope"), (String) record.get("requestedScope"));
        return vo;
    }

    String confirmAuthorization(String pendingId, boolean approve, List<String> scopes, HttpServletRequest request) {
        PendingConsent pending = loadConsent(pendingId, request);
        Map<String, Object> record = pending.record();
        Long uid = pending.uid();
        String clientId = (String) record.get("clientId");
        String redirectUri = (String) record.get("redirectUri");
        String codeChallenge = (String) record.get("codeChallenge");
        OAuthScopes.ConsentGrant grant = null;
        if (approve) {
            OAuthClient client = clients.requireAuthorizationCodeClient(clientId, redirectUri);
            String requested = record.get("requestedScope") instanceof String value ? value : null;
            permissions.normalizeScope(client, requested);
            clients.validatePkce(client, codeChallenge, (String) record.get("codeChallengeMethod"));
            String displayed = record.get("scope") instanceof String value ? value : null;
            grant = permissions.resolveConsent(client, uid, requested, displayed, scopes);
        }
        // 校验失败允许重试；只有原子消费成功的请求能修改授权或取得授权码。
        if (!oauthTokenStore.consumeConsent(pendingId, pending.raw(), oauthProperties.getConsentTtlSeconds())) {
            throw new BusinessException(ResultCode.OAUTH_CONSENT_INVALID);
        }
        if (pending.temporary()) {
            endTemporarySession(request, uid);
        }
        String state = (String) record.get("state");
        if (grant == null) {
            return callback(redirectUri, "error=access_denied", state);
        }
        if (grant.changedScopes() != null) {
            permissions.saveUserScopes(uid, clientId, grant.changedScopes());
        }
        String code = storeAuthorizationCode(clientId, redirectUri, grant.scope(), codeChallenge, uid);
        return callback(redirectUri, "code=" + code, state);
    }
}
