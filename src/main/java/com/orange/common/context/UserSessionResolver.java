package com.orange.common.context;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.util.RedisKeyUtil;
import com.orange.entity.dto.SessionInfo;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 会话凭证只查用户会话命名空间。未命中或记录损坏时由调用方决定返回未登录还是跳转登录页。 */
public final class UserSessionResolver {
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    public UserSessionResolver(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    public SessionInfo resolve(String token) {
        SessionInfo session = resolveForOAuth(token);
        return session != null && !session.isOauthTemporary() ? session : null;
    }

    /** 只有换票和授权确认接受受限会话。 */
    public SessionInfo resolveForOAuth(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String json = redis.opsForValue().get(RedisKeyUtil.token(token));
        if (json == null) {
            return null;
        }
        try {
            SessionInfo session = objectMapper.readValue(json, SessionInfo.class);
            return session != null && session.getUid() != null ? session : null;
        } catch (JsonProcessingException e) {
            return null;
        }
    }
}
