package com.orange.service.impl;

import com.orange.common.enums.OAuthGrantType;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.SignUtil;
import com.orange.entity.po.OAuthClient;
import com.orange.entity.vo.oauth.OAuthClientGrantGroupVO;
import com.orange.entity.vo.oauth.OAuthGrantItemVO;
import com.orange.entity.vo.oauth.RefreshGrantVO;
import com.orange.mapper.oauth.OAuthClientMapper;
import com.orange.mapper.oauth.OAuthGrantMapper;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 依据仍有效的 Redis 记录展示授权。台账仅用于补全历史授权时间。 */
final class OAuthGrantListing {
    private final OAuthTokenIndex index;
    private final OAuthClientMapper clientMapper;
    private final OAuthGrantMapper grantMapper;
    private final OAuthClientPolicy clients;

    OAuthGrantListing(OAuthTokenIndex index, OAuthClientMapper clientMapper,
                      OAuthGrantMapper grantMapper, OAuthClientPolicy clients) {
        this.index = index;
        this.clientMapper = clientMapper;
        this.grantMapper = grantMapper;
        this.clients = clients;
    }

    // 历史令牌没有共同标识，同应用同范围合并展示，避免把换发次数算成授权次数。
    private record GrantKey(String clientId, String scope, String grantId) {}

    List<OAuthClientGrantGroupVO> list(Long uid) {
        Map<GrantKey, OAuthGrantItemVO> items = new HashMap<>();
        Map<String, OAuthGrantItemVO> legacy = new HashMap<>();
        index.forEachActiveToken(uid, token -> {
            Map<String, Object> record = token.record();
            if (!(record.get("clientId") instanceof String clientId) || !StringUtils.hasText(clientId)
                    || !(record.get("scope") instanceof String scope)) return;
            try {
                OAuthScopes.requireStoredScope(scope, ResultCode.OAUTH_TOKEN_INVALID);
            } catch (BusinessException ignored) {
                return;
            }
            String grantId = record.get("grantId") instanceof String id ? id : null;
            GrantKey key = new GrantKey(clientId, scope, grantId);
            OAuthGrantItemVO item = items.computeIfAbsent(key, ignored -> {
                OAuthGrantItemVO created = new OAuthGrantItemVO();
                created.setScope(scope);
                created.setCreatedAt(grantTime(record.get("grantedAt")));
                created.setExpiresInSeconds(0L);
                return created;
            });
            item.setExpiresInSeconds(Math.max(item.getExpiresInSeconds(), token.seconds()));
            if (token.member().startsWith(OAuthTokenIndex.REFRESH_MEMBER_PREFIX)) {
                Long ttl = item.getRefreshExpiresInSeconds();
                if (ttl == null || ttl < token.seconds()) item.setRefreshExpiresInSeconds(token.seconds());
                if (grantId == null) {
                    String refresh = token.member().substring(OAuthTokenIndex.REFRESH_MEMBER_PREFIX.length());
                    legacy.put(SignUtil.sha256(refresh), item);
                }
            }
        });
        if (items.isEmpty()) return List.of();
        if (!legacy.isEmpty()) {
            for (RefreshGrantVO row : grantMapper.selectValidGrants(uid)) {
                OAuthGrantItemVO item = legacy.get(row.getTokenHash());
                // 台账按时间倒序，取合并项中最近的已知授权时间。
                if (item != null && item.getCreatedAt() == null) item.setCreatedAt(row.getCreatedAt());
            }
        }

        Set<String> ids = items.keySet().stream().map(GrantKey::clientId).collect(Collectors.toSet());
        Map<String, OAuthClient> byId = new HashMap<>();
        for (OAuthClient client : clientMapper.selectBatchIds(ids)) byId.put(client.getId(), client);
        Map<String, OAuthClientGrantGroupVO> groups = new LinkedHashMap<>();
        var order = Comparator.<Map.Entry<GrantKey, OAuthGrantItemVO>, LocalDateTime>comparing(
                entry -> entry.getValue().getCreatedAt(), Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(entry -> entry.getKey().clientId())
                .thenComparing(entry -> entry.getKey().scope());
        items.entrySet().stream().sorted(order).forEach(entry -> {
            String id = entry.getKey().clientId();
            OAuthClient client = byId.get(id);
            OAuthClientGrantGroupVO group = groups.computeIfAbsent(id, ignored -> {
                OAuthClientGrantGroupVO created = new OAuthClientGrantGroupVO();
                created.setClientId(id);
                created.setClientName(client == null ? null : client.getClientName());
                return created;
            });
            OAuthGrantItemVO item = entry.getValue();
            item.setRefreshable(item.getRefreshExpiresInSeconds() != null && canRefresh(client));
            group.getGrants().add(item);
        });
        return new ArrayList<>(groups.values());
    }

    private boolean canRefresh(OAuthClient client) {
        if (client == null || !Integer.valueOf(1).equals(client.getOwnerEnabled())
                || !Integer.valueOf(1).equals(client.getAdminApproved())) return false;
        try {
            return clients.isGrantAllowed(client, OAuthGrantType.REFRESH_TOKEN);
        } catch (BusinessException invalidClient) {
            return false;
        }
    }

    private static LocalDateTime grantTime(Object value) {
        if (!(value instanceof String time)) return null;
        try {
            return LocalDateTime.parse(time);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }
}
