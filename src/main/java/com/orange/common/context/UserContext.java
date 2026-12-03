package com.orange.common.context;

import com.orange.common.enums.OAuthScope;
import com.orange.common.exception.BusinessException;
import com.orange.common.enums.ResultCode;

/**
 * 当前登录用户上下文（ThreadLocal）
 *
 * <p>由用户认证拦截器 / OAuth 认证拦截器 / PAT 认证拦截器在请求进入时写入，业务层通过
 * {@link #getUid()} 获取当前用户，通过 {@link #getClientId()} 获取来源客户端标识，
 * 通过 {@link #getScope()} 获取授权范围。</p>
 *
 * <p>三个认证面共用的身份字段封装为一个对象，统一写入和清理。
 * PAT 独有的令牌属性（如 payload 和令牌前缀）由 {@link PatContext} 持有。</p>
 *
 * @author UserCenter
 */
public final class UserContext {

    private static final ThreadLocal<Identity> HOLDER = new ThreadLocal<>();

    private record Identity(Long uid, String clientId, String scope) {
    }

    private UserContext() {
    }

    /**
     * 写入当前请求的完整身份
     *
     * @param uid      用户 uid
     * @param clientId 来源客户端 id（对应 oauth_client.client_id）
     * @param scope    OAuth 或 PAT 授权范围（逗号分隔），用户会话传 null
     */
    public static void set(Long uid, String clientId, String scope) {
        HOLDER.set(new Identity(uid, clientId, scope));
    }

    /**
     * 获取当前用户 uid
     *
     * @return 用户 uid
     */
    public static Long getUid() {
        Identity identity = HOLDER.get();
        return identity == null ? null : identity.uid();
    }

    /**
     * 获取来源客户端标识
     *
     * @return 来源客户端 id，缺失时返回 null
     */
    public static String getClientId() {
        Identity identity = HOLDER.get();
        return identity == null ? null : identity.clientId();
    }

    /**
     * 获取 OAuth 或 PAT 授权范围
     *
     * @return 授权范围，缺失时返回 null
     */
    public static String getScope() {
        Identity identity = HOLDER.get();
        return identity == null ? null : identity.scope();
    }

    /**
     * 校验当前 OAuth 或 PAT 令牌已获得指定 scope。
     *
     * <p>令牌 scope 含元范围 {@link OAuthScope#ALL}（由管理员手工写库授予的机密客户端）时，
     * 视为已获得全部范围，直接放行。粗粒度范围可以覆盖其细粒度子范围（例如
     * {@code gama-data.read} 覆盖 {@code arknights-data.read}），判断逻辑见
     * {@link OAuthScope#covers(String, OAuthScope)}。</p>
     *
     * @param required 所需授权范围
     */
    public static void requireScope(OAuthScope required) {
        String currentScope = getScope();
        if (currentScope == null || currentScope.isBlank()) {
            throw new BusinessException(ResultCode.FORBIDDEN, "缺少授权范围: " + required.getCode());
        }
        boolean granted = java.util.Arrays.stream(currentScope.split(","))
                .map(String::trim)
                .anyMatch(value -> OAuthScope.covers(value, required));
        if (!granted) {
            throw new BusinessException(ResultCode.FORBIDDEN, "缺少授权范围: " + required.getCode());
        }
    }

    /**
     * 获取当前用户 uid，未登录时抛出异常
     *
     * @return 用户 uid
     */
    public static Long requireUid() {
        Long uid = getUid();
        if (uid == null) {
            throw new BusinessException(ResultCode.NOT_LOGIN);
        }
        return uid;
    }

    /**
     * 清理上下文，防止线程复用导致数据串号
     *
     * <p>PAT 侧另有 {@link PatContext}，由 {@code PatAuthInterceptor} 在同一处清理。</p>
     */
    public static void clear() {
        HOLDER.remove();
    }
}
