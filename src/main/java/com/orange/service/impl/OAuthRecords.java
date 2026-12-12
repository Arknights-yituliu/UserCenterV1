package com.orange.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/** OAuth 的 Redis 记录编解码。原子消费和轮转仍使用读取到的原始 JSON 比对。 */
final class OAuthRecords {
    private static final TypeReference<Map<String, Object>> RECORD = new TypeReference<>() {};

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    OAuthRecords(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    void put(String key, Object value, long ttlSeconds) {
        redis.opsForValue().set(key, encode(value), ttlSeconds, TimeUnit.SECONDS);
    }

    Map<String, Object> get(String key) {
        String json = redis.opsForValue().get(key);
        return json == null ? null : decode(json);
    }

    String encode(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "OAuth 数据序列化失败");
        }
    }

    Map<String, Object> decode(String json) {
        try {
            return objectMapper.readValue(json, RECORD);
        } catch (JsonProcessingException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "OAuth 数据反序列化失败");
        }
    }
}
