package com.orange.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.config.OAuthProperties;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.RedisKeyUtil;
import com.orange.entity.po.OAuthClient;
import com.orange.entity.po.OAuthUserScope;
import com.orange.entity.vo.oauth.ScopeItemVO;
import com.orange.mapper.oauth.OAuthClientMapper;
import com.orange.mapper.oauth.OAuthGrantMapper;
import com.orange.mapper.oauth.OAuthUserScopeMapper;
import com.orange.mapper.user.UserInfoMapper;
import com.orange.service.OAuthTokenStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OAuthConsentScopeTest {
    private static final String PENDING = """
            {"uid":9,"clientId":"app","redirectUri":"https://app.example.org/",
             "requestedScope":"user.read","scope":"user.read,user.profile",
             "state":"","codeChallenge":"","codeChallengeMethod":""}
            """;
    @Mock private OAuthClientMapper clients;
    @Mock private OAuthGrantMapper grants;
    @Mock private OAuthUserScopeMapper preferences;
    @Mock private UserInfoMapper users;
    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> values;
    @Mock private SetOperations<String, String> sets;
    @Mock private OAuthTokenStore store;
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final ObjectMapper json = new ObjectMapper();
    private OAuthTokenServiceImpl service;

    @BeforeEach
    void setUp() {
        OAuthClient client = new OAuthClient();
        client.setId("app");
        client.setAuthMethods("client_secret_post");
        client.setGrantTypes("authorization_code");
        client.setRedirectUris("https://app.example.org/");
        client.setScopes("user.read,user.profile");
        client.setOwnerEnabled(1);
        client.setAdminApproved(1);
        when(clients.selectById("app")).thenReturn(client);
        request.addHeader("Authorization", "Bearer session");
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(RedisKeyUtil.token("session"))).thenReturn("{\"uid\":9}");
        service = new OAuthTokenServiceImpl(clients, grants, preferences, users, redis, json, store,
                new OAuthProperties("admin@example.org", "https://auth.example.org/login",
                        "https://auth.example.org/consent", ""));
    }

    @Test
    void requestAndDefaultsAreDistinctAndOldConsentDoesNotInventARequest() {
        when(values.get(RedisKeyUtil.oauthConsent("p"))).thenReturn(PENDING,
                PENDING.replace("\"requestedScope\":\"user.read\",", ""));
        var info = service.getConsentInfo("p", request);
        assertEquals(List.of("user.read"), info.getRequestedScopes().stream().map(ScopeItemVO::getCode).toList());
        assertEquals(List.of("user.read", "user.profile"), info.getScopes().stream().map(ScopeItemVO::getCode).toList());
        assertTrue(info.getGrantedScopes().isEmpty());
        assertTrue(info.getSelectableScopes().stream().anyMatch(item -> item.getCode().equals("config.read")));
        assertNull(service.getConsentInfo("p", request).getRequestedScopes());
    }

    @Test
    void editedConsentCannotOverwritePreferencesChangedOnAnotherDevice() {
        when(values.get(RedisKeyUtil.oauthConsent("p"))).thenReturn(PENDING);
        OAuthUserScope preference = new OAuthUserScope();
        preference.setScopes("config.read");
        when(preferences.selectByUidAndClient(9L, "app")).thenReturn(preference);
        BusinessException error = assertThrows(BusinessException.class, () ->
                service.confirmAuthorization("p", true, List.of("user.read"), request));
        assertEquals(ResultCode.OAUTH_CONSENT_INVALID.getCode(), error.getCode());
        verify(preferences, never()).upsert(anyLong(), anyString(), anyString());
        verifyNoInteractions(store, grants, sets);
    }

    @Test
    void editedSelectionUpdatesBothExistingTokensAndNewCodeOnce() throws Exception {
        when(values.get(RedisKeyUtil.oauthConsent("p"))).thenReturn(PENDING);
        when(store.consumeConsent("p", PENDING, 300L)).thenReturn(true, false);
        when(redis.opsForSet()).thenReturn(sets);
        when(sets.members(RedisKeyUtil.uidOauth(9L))).thenReturn(Set.of("access:a", "refresh:r"));
        String access = RedisKeyUtil.oauthAccess("a");
        String refresh = RedisKeyUtil.oauthRefresh("r");
        for (String key : List.of(access, refresh)) {
            when(values.get(key)).thenReturn("{\"uid\":9,\"clientId\":\"app\",\"scope\":\"user.profile\"}");
            when(redis.getExpire(key, TimeUnit.SECONDS)).thenReturn(91L);
        }
        service.confirmAuthorization("p", true, List.of("user.read"), request);
        assertThrows(BusinessException.class, () ->
                service.confirmAuthorization("p", true, List.of("user.read"), request));
        verify(preferences).upsert(9L, "app", "user.read");
        verify(grants).updateScopeByUidAndClient(9L, "app", "user.read");
        ArgumentCaptor<String> payloads = ArgumentCaptor.forClass(String.class);
        verify(values).set(eq(access), payloads.capture(), eq(91L), eq(TimeUnit.SECONDS));
        verify(values).set(eq(refresh), payloads.capture(), eq(91L), eq(TimeUnit.SECONDS));
        verify(values).set(anyString(), payloads.capture(), eq(300L), eq(TimeUnit.SECONDS));
        for (String payload : payloads.getAllValues()) {
            assertEquals("user.read", json.readTree(payload).get("scope").asText());
        }
    }
}
