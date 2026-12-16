package com.orange.common.util;

import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.exception.RateLimitedException;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.concurrent.TimeUnit;

/**
 * Redis 限流工具：基于 INCR + 过期时间的固定窗口计数器
 *
 * @author UserCenter
 */
public final class RedisRateLimiter {

    private RedisRateLimiter() {
    }

    /**
     * 尝试获取一次额度
     *
     * <p>首次调用时写入过期时间，窗口内计数超过 limit 则拒绝。</p>
     *
     * @param redis       Redis 客户端
     * @param key         限流 key
     * @param limit       窗口内允许的最大次数
     * @param ttlSeconds  窗口时长（秒）
     * @return true=允许，false=超限
     */
    public static boolean tryAcquire(StringRedisTemplate redis, String key, long limit, long ttlSeconds) {
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redis.expire(key, ttlSeconds, TimeUnit.SECONDS);
        }
        return count == null || count <= limit;
    }

    /** 只在超限时查询当前窗口的剩余时间，不续期或重置计数器。 */
    public static void acquireOrThrow(StringRedisTemplate redis, String key, long limit, long seconds,
                                      ResultCode error) {
        if (!tryAcquire(redis, key, limit, seconds)) {
            throw rejection(redis, key, error);
        }
    }

    public static BusinessException rejection(StringRedisTemplate redis, String key, ResultCode error) {
        Long millis = redis.getExpire(key, TimeUnit.MILLISECONDS);
        if (millis == null || millis < 0) {
            // 计数键可能在两次操作之间过期，此时不编造完整的等待窗口。
            return new BusinessException(error);
        }
        return new RateLimitedException(error, Math.max(1L, (millis + 999L) / 1000L));
    }
}
