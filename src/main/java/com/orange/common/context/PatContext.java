package com.orange.common.context;

import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.service.PatPrincipal;
import com.orange.common.util.PatGameTarget;

import java.util.function.Function;

/**
 * 当前 PAT 上下文（ThreadLocal）
 *
 * <p>由 {@link com.orange.interceptor.PatAuthInterceptor} 在请求进入时写入，只服务
 * {@code /pat/**}。与 {@link UserContext} 分开持有：后者放三个认证面共有的身份字段
 * （uid / clientId / scope），本类放 PAT 独有的令牌属性。</p>
 *
 * <p>存的是整个 {@link PatPrincipal} 而不是逐个字段的 ThreadLocal：令牌以后新增字段时
 * 只改 principal，不必动上下文类，也不会出现「新增字段忘记清理」导致的线程复用串号。</p>
 *
 * @author UserCenter
 */
public final class PatContext {

    private static final ThreadLocal<PatPrincipal> HOLDER = new ThreadLocal<>();

    private PatContext() {
    }

    /**
     * 写入当前 PAT 主体
     *
     * @param principal 令牌主体
     */
    public static void set(PatPrincipal principal) {
        HOLDER.set(principal);
    }

    /**
     * 获取当前 PAT 主体，缺失时按未登录处理
     *
     * @return 令牌主体
     */
    public static PatPrincipal require() {
        PatPrincipal principal = HOLDER.get();
        if (principal == null) {
            throw new BusinessException(ResultCode.NOT_LOGIN, "缺少 PAT 上下文");
        }
        return principal;
    }

    /** 仅供读取路径使用，普通用户和 OAuth 继续使用原有选档规则。 */
    public static boolean readsLatest(String game) {
        PatPrincipal principal = HOLDER.get();
        return principal != null && PatGameTarget.forRead(principal.getPayload(), game) == null;
    }

    /** 选档后在同一个事务中锁定本人绑定，防止等待期间解绑、重建或撤销。 */
    public static void verifySelectedBinding(Long selected, Long locked) {
        if (selected == null || selected <= 0 || !selected.equals(locked) || !require().lockActiveToken()) {
            throw new BusinessException(ResultCode.PAT_PROFILE_DENIED);
        }
    }

    /** PAT 请求先锁定本人当前绑定，再确认令牌没有在等待期间被撤销。 */
    public static void verifyBinding(String game, Function<PatGameTarget, Long> lockBinding) {
        PatPrincipal principal = HOLDER.get();
        if (principal == null) return;
        var target = PatGameTarget.require(principal.getPayload(), game);
        Long binding = lockBinding.apply(target);
        if (binding == null || binding <= 0 || !principal.lockActiveToken()) {
            throw new BusinessException(ResultCode.PAT_PROFILE_DENIED);
        }
    }

    /**
     * 清理上下文，防止线程复用导致数据串号
     */
    public static void clear() {
        HOLDER.remove();
    }
}
