package com.orange.service.impl;

import com.orange.common.exception.BusinessException;
import com.orange.common.util.LogUtil;
import com.orange.common.util.OAuthScopeMigrationUtil;
import com.orange.common.util.RedisKeyUtil;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 统一维护 OAuth 令牌的用户索引和轮转家族索引。 */
final class OAuthTokenIndex {
    /** uid 反向索引中 access_token 成员前缀 */
    static final String ACCESS_MEMBER_PREFIX = "access:";

    /** uid 反向索引中 refresh_token 成员前缀 */
    static final String REFRESH_MEMBER_PREFIX = "refresh:";

    /** 反向索引惰性清理触发概率分母（每签发 1/100 概率触发一次） */
    private static final int GRANT_INDEX_CLEANUP_PROBABILITY = 100;

    /** 反向索引惰性清理最小集合规模：成员太少时清理价值低，直接跳过 */
    private static final int GRANT_INDEX_CLEANUP_MIN_SIZE = 500;

    /** 反向索引单次惰性清理最多检查的成员数，避免一次性拉取整表造成长尾 */
    private static final int GRANT_INDEX_CLEANUP_CHECK_LIMIT = 200;
    private final StringRedisTemplate redis;
    private final OAuthRecords records;

    OAuthTokenIndex(StringRedisTemplate redis, OAuthRecords records) {
        this.redis = redis;
        this.records = records;
    }

    void revokeClient(Long uid, String clientId) {
        String indexKey = RedisKeyUtil.uidOauth(uid);
        forEachClientToken(uid, clientId, token -> {
            redis.delete(token.key());
            redis.opsForSet().remove(indexKey, token.member());
        });
    }

    /** 只更新仍在有效期内的令牌，保留原有剩余 TTL。 */
    void syncScopes(Long uid, String clientId, String scope) {
        forEachClientToken(uid, clientId, token -> {
            // 重新授权可能同步用户选择，不能将已判失效的旧凭证重新激活。
            if (OAuthScopeMigrationUtil.containsLegacyScope((String) token.record().get("scope"))) {
                return;
            }
            Long ttl = redis.getExpire(token.key(), TimeUnit.SECONDS);
            if (ttl != null && ttl > 0) {
                token.record().put("scope", scope);
                records.put(token.key(), token.record(), ttl);
            }
        });
    }

    private record IndexedToken(String member, String key, Map<String, Object> record) {}

    private void forEachClientToken(Long uid, String clientId, Consumer<IndexedToken> action) {
        String indexKey = RedisKeyUtil.uidOauth(uid);
        Set<String> members = redis.opsForSet().members(indexKey);
        if (members == null) {
            return;
        }
        for (String member : members) {
            String key = tokenKey(member);
            if (key == null) {
                continue;
            }
            String raw = redis.opsForValue().get(key);
            if (raw == null) {
                redis.opsForSet().remove(indexKey, member);
                continue;
            }
            Map<String, Object> record = ownedRecord(uid, raw);
            if (record != null && Objects.equals(clientId, record.get("clientId"))) {
                action.accept(new IndexedToken(member, key, record));
            }
        }
    }

    private Map<String, Object> ownedRecord(Long uid, String raw) {
        try {
            Map<String, Object> record = records.decode(raw);
            if (record != null && record.get("uid") instanceof Number owner && uid.toString().equals(owner.toString())) {
                return record;
            }
        } catch (BusinessException ignored) {
            // 单条记录损坏不能阻止用户查看或撤销其他授权。
        }
        return null;
    }

    record ActiveToken(String member, Map<String, Object> record, long seconds) {}

    /** 只查本人的索引。按批读取令牌和实际 TTL，避免逐条往返 Redis。 */
    void forEachActiveToken(Long uid, Consumer<ActiveToken> action) {
        Set<String> members = redis.opsForSet().members(RedisKeyUtil.uidOauth(uid));
        if (members == null || members.isEmpty()) return;
        List<String> indexed = members.stream().filter(member -> tokenKey(member) != null).toList();
        final int batchSize = 200;
        for (int start = 0; start < indexed.size(); start += batchSize) {
            List<String> batch = indexed.subList(start, Math.min(start + batchSize, indexed.size()));
            List<Object> values = redis.executePipelined((RedisCallback<Object>) connection -> {
                for (String member : batch) {
                    byte[] key = tokenKey(member).getBytes(StandardCharsets.UTF_8);
                    connection.stringCommands().get(key);
                    connection.keyCommands().pTtl(key);
                }
                return null;
            });
            for (int i = 0; i < batch.size(); i++) {
                if (!(values.get(i * 2) instanceof String raw)
                        || !(values.get(i * 2 + 1) instanceof Long ttl) || ttl <= 0) continue;
                Map<String, Object> record = ownedRecord(uid, raw);
                if (record != null) action.accept(new ActiveToken(batch.get(i), record, (ttl - 1) / 1000 + 1));
            }
        }
    }

    /**
     * 把反向索引成员（access:/refresh: 前缀）映射为对应的令牌 key
     *
     * @param member 反向索引成员
     * @return 令牌 key；无法识别的成员返回 null
     */
    static String tokenKey(String member) {
        if (member.startsWith(ACCESS_MEMBER_PREFIX)) {
            String token = member.substring(ACCESS_MEMBER_PREFIX.length());
            return RedisKeyUtil.oauthAccess(token);
        }
        if (member.startsWith(REFRESH_MEMBER_PREFIX)) {
            String token = member.substring(REFRESH_MEMBER_PREFIX.length());
            return RedisKeyUtil.oauthRefresh(token);
        }
        return null;
    }

    /**
     * 把令牌成员登记进令牌家族索引
     *
     * <p>家族索引整体 TTL 只在小于成员有效期时才被延长，保证家族不会先于成员过期而失去
     * 整族吊销能力，也不会因为登记短期 access 而缩短已有的家族有效期。</p>
     *
     * @param familyId   令牌家族标识（为空表示未开启轮转，直接跳过）
     * @param member     索引成员（access:{token} 或 refresh:{token}）
     * @param ttlSeconds 该成员的有效期（秒）
     */
    void addFamilyMember(String familyId, String member, long ttlSeconds) {
        if (!StringUtils.hasText(familyId) || ttlSeconds <= 0) {
            return;
        }
        String familyKey = RedisKeyUtil.oauthFamily(familyId);
        redis.opsForSet().add(familyKey, member);
        Long remaining = redis.getExpire(familyKey, TimeUnit.SECONDS);
        if (remaining == null || remaining < ttlSeconds) {
            redis.expire(familyKey, ttlSeconds, TimeUnit.SECONDS);
        }
    }

    void revokeFamily(String familyId, Long uid) {
        if (!StringUtils.hasText(familyId)) {
            return;
        }
        try {
            String familyKey = RedisKeyUtil.oauthFamily(familyId);
            Set<String> members = redis.opsForSet().members(familyKey);
            if (members != null) {
                for (String member : members) {
                    String tokenKey = tokenKey(member);
                    if (tokenKey == null) {
                        // 无法识别的成员（历史格式/脏数据）：跳过，不做删除以免误删他键
                        continue;
                    }
                    redis.delete(tokenKey);
                    if (uid != null) {
                        redis.opsForSet().remove(RedisKeyUtil.uidOauth(uid), member);
                    }
                }
            }
            redis.delete(familyKey);
        } catch (Exception e) {
            LogUtil.warn(OAuthTokenIndex.class, "[OAuth] 清理重放家族的令牌失败: familyId={}", familyId, e);
        }
    }

    /** 随机抽取有限个成员，避免为清理过期令牌而把整个用户索引读回应用。 */
    void cleanupExpiredMembers(Long uid) {
        if (ThreadLocalRandom.current().nextInt(GRANT_INDEX_CLEANUP_PROBABILITY) != 0) {
            return;
        }
        String indexKey = RedisKeyUtil.uidOauth(uid);
        try {
            Long size = redis.opsForSet().size(indexKey);
            if (size == null || size < GRANT_INDEX_CLEANUP_MIN_SIZE) {
                return;
            }
            Set<String> sample = redis.opsForSet().distinctRandomMembers(indexKey, GRANT_INDEX_CLEANUP_CHECK_LIMIT);
            if (sample == null) {
                return;
            }
            for (String member : sample) {
                String key = tokenKey(member);
                if (key != null && !Boolean.TRUE.equals(redis.hasKey(key))) {
                    redis.opsForSet().remove(indexKey, member);
                }
            }
        } catch (Exception e) {
            LogUtil.warn(OAuthTokenIndex.class, "[OAuth] 反向索引惰性清理失败: uid={}", uid, e);
        }
    }
}
