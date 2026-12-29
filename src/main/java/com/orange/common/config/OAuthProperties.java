package com.orange.common.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;

/**
 * OAuth2 授权服务器参数。
 * 邮箱和页面地址读取顶层 oauth 配置，有效期、缓存刷新周期及客户端配额直接在此类维护。
 *
 * @author UserCenter
 */
@Component("oauthProperties")
public class OAuthProperties {

    /** OAuth 客户端注册或更新后的管理员通知邮箱；留空则不发送。 */
    private final String adminEmail;

    /** access_token 默认有效期（秒）：2 小时，客户端可单独指定。 */
    private final long accessTokenTtlSeconds = 7200L;

    /** refresh_token 默认有效期（秒）：90 天，客户端可单独指定。 */
    private final long refreshTokenTtlSeconds = 7776000L;

    /**
     * refresh_token 轮转宽限期（秒），建议不小于客户端网络重试窗口。
     * 宽限期内重放旧凭证返回同一份新凭证，超出后作废整条令牌家族。
     */
    private final long refreshRotationGraceSeconds = 60L;

    /** 授权码有效期（秒）：5 分钟。 */
    private final long authorizationCodeTtlSeconds = 300L;

    /** authorize 未登录时跳转的登录页地址；留空则返回未登录错误（80001）。 */
    private final String loginPageUrl;

    /** 代理终止 TLS 时，登录页应回到授权服务的公网 HTTPS 端点。未配置时沿用请求地址。 */
    private final String publicAuthorizeUrl;

    /** 跨站登录票据有效期（秒）：5 分钟，一次性使用。 */
    private final long loginTicketTtlSeconds = 300L;

    /** requireAuthConsent=1 的客户端授权时跳转的确认页地址。 */
    private final String consentPageUrl;

    /** 授权确认单有效期（秒）：5 分钟。 */
    private final long consentTtlSeconds = 300L;

    /** OAuth 客户端已审批 Origin 白名单的本地缓存刷新周期（毫秒）：60 秒。 */
    private final long originCacheRefreshMs = 60000L;

    /** 单个开发者账号可注册的 OAuth 客户端数量上限。 */
    private final int maxClientsPerOwner = 5;

    public OAuthProperties(
            @Value("${oauth.admin-email:}") String adminEmail,
            @Value("${oauth.login-page-url:}") String loginPageUrl,
            @Value("${oauth.consent-page-url:}") String consentPageUrl,
            @Value("${oauth.public-origin:}") String publicOrigin) {
        this.adminEmail = adminEmail;
        this.loginPageUrl = loginPageUrl;
        this.consentPageUrl = consentPageUrl;
        this.publicAuthorizeUrl = buildPublicAuthorizeUrl(publicOrigin);
    }

    private static String buildPublicAuthorizeUrl(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        URI origin = URI.create(value.trim());
        if (!"https".equalsIgnoreCase(origin.getScheme()) || origin.getHost() == null
                || origin.getRawUserInfo() != null || origin.getPort() == 0 || origin.getPort() > 65535
                || !(origin.getRawPath().isEmpty() || "/".equals(origin.getRawPath()))
                || origin.getRawQuery() != null || origin.getRawFragment() != null) {
            throw new IllegalArgumentException("oauth.public-origin 必须是 HTTPS 源地址，例如 https://auth.example.org");
        }
        return origin.resolve("/oauth2/authorize").toASCIIString();
    }

    public String getAdminEmail() {
        return adminEmail;
    }

    public long getAccessTokenTtlSeconds() {
        return accessTokenTtlSeconds;
    }

    public long getRefreshTokenTtlSeconds() {
        return refreshTokenTtlSeconds;
    }

    public long getRefreshRotationGraceSeconds() {
        return refreshRotationGraceSeconds;
    }

    public long getAuthorizationCodeTtlSeconds() {
        return authorizationCodeTtlSeconds;
    }

    public String getLoginPageUrl() {
        return loginPageUrl;
    }

    public String getPublicAuthorizeUrl() {
        return publicAuthorizeUrl;
    }

    public long getLoginTicketTtlSeconds() {
        return loginTicketTtlSeconds;
    }

    public String getConsentPageUrl() {
        return consentPageUrl;
    }

    public long getConsentTtlSeconds() {
        return consentTtlSeconds;
    }

    public long getOriginCacheRefreshMs() {
        return originCacheRefreshMs;
    }

    public int getMaxClientsPerOwner() {
        return maxClientsPerOwner;
    }
}
