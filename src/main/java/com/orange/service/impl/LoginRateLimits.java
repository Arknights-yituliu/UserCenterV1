package com.orange.service.impl;

import com.orange.common.config.OAuthDirectProperties;
import com.orange.common.config.UserAccentProperties;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.exception.RateLimitedException;
import com.orange.common.util.RedisKeyUtil;
import com.orange.common.util.RedisRateLimiter;
import com.orange.entity.po.UserInfo;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** 主站与直连按入口限制请求次数，共用账号登录失败计数和锁定窗口。 */
final class LoginRateLimits {
    private final StringRedisTemplate redis;
    private final UserAccentProperties users;
    private final OAuthDirectProperties direct;

    LoginRateLimits(StringRedisTemplate redis, UserAccentProperties users, OAuthDirectProperties direct) {
        this.redis = redis;
        this.users = users;
        this.direct = direct;
    }

    void login(String sourceIp) {
        acquire("login-ip", normalize(sourceIp), users.getLoginIpLimit(), users.getLoginIpWindowSeconds());
    }

    void directSession(String clientId, String sourceIp) {
        String ip = normalize(sourceIp);
        acquire("direct-session-ip", ip, direct.getSessionIpLimit(), direct.getSessionWindowSeconds());
        acquire("direct-session-client-ip", clientId + ":" + ip,
                direct.getSessionClientIpLimit(), direct.getSessionWindowSeconds());
    }

    void directLogin(String sourceIp, String account) {
        acquire("direct-login-ip", normalize(sourceIp),
                direct.getLoginIpRequestLimit(), direct.getLoginIpRequestWindowSeconds());
        // 在读取 channel 前检查锁定状态。校验凭证时再次检查，防止期间被其他请求锁定。
        checkLoginLock(normalize(account));
    }

    void register(String biz, String sourceIp, String email) {
        acquire(biz + "-ip", normalize(sourceIp), users.getRegisterIpLimit(), users.getRegisterIpWindowSeconds());
        String address = normalize(email);
        if (!address.isEmpty()) {
            acquire(biz + "-email", address, users.getRegisterEmailLimit(), users.getRegisterWindowSeconds());
        }
    }

    private void acquire(String biz, String target, long limit, long seconds) {
        RedisRateLimiter.acquireOrThrow(redis, RedisKeyUtil.rate(biz, target), limit, seconds,
                ResultCode.IP_RATE_LIMITED);
    }

    UserInfo verify(String account, Supplier<UserInfo> authenticate) {
        String normalized = normalize(account);
        checkLoginLock(normalized);
        UserInfo user;
        try {
            user = authenticate.get();
        } catch (BusinessException e) {
            if (e.getCode() != ResultCode.PARAM_ERROR.getCode()) {
                recordLoginFail(normalized);
            }
            throw e;
        }
        redis.delete(RedisKeyUtil.loginFail(normalized));
        redis.delete(RedisKeyUtil.loginLock(normalized));
        return user;
    }

    private void checkLoginLock(String account) {
        if (account.isEmpty()) return;
        String key = RedisKeyUtil.loginLock(account);
        if (Boolean.TRUE.equals(redis.hasKey(key))) {
            throw RedisRateLimiter.rejection(redis, key, ResultCode.LOGIN_LOCKED);
        }
    }

    private void recordLoginFail(String account) {
        String failKey = RedisKeyUtil.loginFail(account);
        Long count = redis.opsForValue().increment(failKey);
        if (count != null && count == 1L) {
            redis.expire(failKey, users.getLoginFailWindowSeconds(), TimeUnit.SECONDS);
        }
        if (count != null && count >= users.getLoginFailLimit()) {
            redis.opsForValue().set(RedisKeyUtil.loginLock(account), "1", users.getLoginLockSeconds(), TimeUnit.SECONDS);
            redis.delete(failKey);
            throw new RateLimitedException(ResultCode.LOGIN_LOCKED, users.getLoginLockSeconds());
        }
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
