package com.orange.service.impl;

import com.orange.common.enums.OAuthClientAuthMethod;
import com.orange.common.enums.OAuthGrantType;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.entity.po.OAuthClient;
import com.orange.mapper.oauth.OAuthClientMapper;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** 集中校验客户端状态、认证方式、授权类型、回调地址与 PKCE。 */
final class OAuthClientPolicy {
    private static final String CODE_CHALLENGE_METHOD_S256 = "S256";

    private final OAuthClientMapper oauthClientMapper;
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    OAuthClientPolicy(OAuthClientMapper oauthClientMapper) {
        this.oauthClientMapper = oauthClientMapper;
    }

    OAuthClient getClient(String clientId) {
        OAuthClient client = oauthClientMapper.selectById(clientId);
        if (client == null) {
            throw new BusinessException(ResultCode.OAUTH_CLIENT_INVALID);
        }
        return client;
    }

    /** 加载客户端并校验启用状态。 */
    OAuthClient requireEnabledClient(String clientId) {
        if (!StringUtils.hasText(clientId)) {
            throw new BusinessException(ResultCode.OAUTH_CLIENT_INVALID);
        }
        OAuthClient client = getClient(clientId);
        if (!Integer.valueOf(1).equals(client.getOwnerEnabled())) {
            throw new BusinessException(ResultCode.OAUTH_CLIENT_INVALID);
        }
        if (!Integer.valueOf(1).equals(client.getAdminApproved())) {
            throw new BusinessException(ResultCode.OAUTH_CLIENT_BANNED);
        }
        return client;
    }

    void requireDirectClient(String clientId) {
        requireDirectAuth(requireEnabledClient(clientId));
    }

    /** 旧系统直连必须先校验机密客户端凭证，再检查直连权限。 */
    void authenticateDirectClient(String clientId, String clientSecret) {
        OAuthClient client = requireEnabledClient(clientId);
        if (OAuthClientAuthMethod.NONE.matches(client.getAuthMethods())) {
            throw new BusinessException(ResultCode.OAUTH_SECRET_INVALID, "公共客户端不能使用旧系统直连登录");
        }
        authenticateClient(client, clientSecret);
        requireDirectAuth(client);
    }

    private void requireDirectAuth(OAuthClient client) {
        if (!Integer.valueOf(1).equals(client.getDirectAuthEnabled())) {
            throw new BusinessException(ResultCode.OAUTH_DIRECT_AUTH_NOT_ALLOWED);
        }
    }

    OAuthClient requireAuthorizationCodeClient(String clientId, String redirectUri) {
        OAuthClient client = requireEnabledClient(clientId);
        requireGrantAllowed(client, OAuthGrantType.AUTHORIZATION_CODE);
        checkRedirectUri(client, redirectUri);
        return client;
    }

    /**
     * 校验回调地址是否在白名单内（精确匹配）
     *
     * @param client      客户端实体
     * @param redirectUri 回调地址
     */
    private void checkRedirectUri(OAuthClient client, String redirectUri) {
        if (!StringUtils.hasText(redirectUri) || !StringUtils.hasText(client.getRedirectUris())) {
            throw new BusinessException(ResultCode.OAUTH_REDIRECT_URI_INVALID);
        }
        Set<String> whitelist = new HashSet<>(Arrays.asList(client.getRedirectUris().split(",")));
        if (!whitelist.contains(redirectUri)) {
            throw new BusinessException(ResultCode.OAUTH_REDIRECT_URI_INVALID);
        }
    }

    /**
     * 强制要求客户端登记指定授权类型。
     *
     * <p>数据库仍使用英文逗号保存 grantTypes。解析时逐项严格校验白名单；若发现空项
     * 或未知值，说明存量配置发生漂移，此时拒绝服务而不是猜测管理员意图。</p>
     *
     * @param client    客户端实体
     * @param grantType 当前流程要求的授权类型
     */
    void requireGrantAllowed(OAuthClient client, OAuthGrantType grantType) {
        if (!isGrantAllowed(client, grantType)) {
            throw new BusinessException(ResultCode.OAUTH_GRANT_INVALID,
                    "客户端未登记授权类型: " + grantType.getValue());
        }
    }

    /**
     * 判断客户端是否登记授权类型，同时验证整段数据库配置没有未知值。
     *
     * @param client    客户端实体
     * @param grantType 要查询的授权类型
     * @return 是否登记
     */
    boolean isGrantAllowed(OAuthClient client, OAuthGrantType grantType) {
        if (!StringUtils.hasText(client.getGrantTypes())) {
            throw new BusinessException(ResultCode.OAUTH_CLIENT_INVALID, "客户端 grant_types 配置为空");
        }
        boolean allowed = false;
        for (String configured : client.getGrantTypes().split(",", -1)) {
            if (!OAuthGrantType.supports(configured)) {
                throw new BusinessException(ResultCode.OAUTH_CLIENT_INVALID,
                        "客户端存在不受支持的 grant_types 配置");
            }
            if (grantType.matches(configured)) {
                allowed = true;
            }
        }
        return allowed;
    }

    /**
     * 严格按数据库声明的认证方式执行客户端认证。
     *
     * <p>{@code none} 客户端必须没有存量密钥；即使请求附带了 client_secret 也不把它
     * 当作认证依据。{@code client_secret_post} 客户端则必须同时具备 BCrypt 哈希和
     * 正确的表单密钥。未知声明一律视为客户端配置错误。</p>
     *
     * @param client       客户端实体
     * @param clientSecret 请求携带的密钥
     */
    void authenticateClient(OAuthClient client, String clientSecret) {
        String authMethod = client.getAuthMethods();
        if (OAuthClientAuthMethod.NONE.matches(authMethod)) {
            if (StringUtils.hasText(client.getClientSecret())) {
                throw new BusinessException(ResultCode.OAUTH_CLIENT_INVALID, "公共客户端配置不一致");
            }
            return;
        }
        if (OAuthClientAuthMethod.CLIENT_SECRET_POST.matches(authMethod)) {
            if (!StringUtils.hasText(client.getClientSecret())
                    || !StringUtils.hasText(clientSecret)
                    || !passwordEncoder.matches(clientSecret, client.getClientSecret())) {
                throw new BusinessException(ResultCode.OAUTH_SECRET_INVALID);
            }
            return;
        }
        throw new BusinessException(ResultCode.OAUTH_CLIENT_INVALID, "客户端认证方式不受支持");
    }

    /**
     * 判断客户端是否强制 PKCE
     *
     * @param client 客户端实体
     * @return 是否强制
     */
    boolean isPkceRequired(OAuthClient client) {
        return Integer.valueOf(1).equals(client.getRequirePkce())
                || OAuthClientAuthMethod.NONE.matches(client.getAuthMethods());
    }

    /**
     * PKCE 预校验：携带 challenge 时必须为 S256；公共客户端或配置强制 PKCE 的客户端必须携带 challenge。
     *
     * <p>公共客户端的判断依据是 auth_methods 声明，不再从 client_secret 是否为空推断。
     * 这样残留密钥会在客户端认证阶段被作为配置漂移拒绝，而不会悄悄改变客户端类型。</p>
     *
     * @param client              客户端实体
     * @param codeChallenge       PKCE code_challenge（可空）
     * @param codeChallengeMethod PKCE 算法
     */
    void validatePkce(OAuthClient client, String codeChallenge, String codeChallengeMethod) {
        if (StringUtils.hasText(codeChallenge)) {
            if (!CODE_CHALLENGE_METHOD_S256.equals(codeChallengeMethod)) {
                throw new BusinessException(ResultCode.OAUTH_PKCE_INVALID, "code_challenge_method 仅支持 S256");
            }
        } else if (isPkceRequired(client)) {
            throw new BusinessException(ResultCode.OAUTH_PKCE_INVALID, "该客户端必须使用 PKCE");
        }
    }
}
