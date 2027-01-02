package com.orange.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.config.OAuthProperties;
import com.orange.common.context.OAuthTokenResolver;
import com.orange.common.context.UserContext;
import com.orange.interceptor.OAuthAuthInterceptor;
import com.orange.entity.dto.oauth.LoginTicketRequest;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.OAuthUtil;
import com.orange.common.util.RedisKeyUtil;
import com.orange.common.util.SignUtil;
import com.orange.entity.po.OAuthClient;
import com.orange.entity.po.OAuthGrant;
import com.orange.entity.po.OAuthUserScope;
import com.orange.entity.po.UserInfo;
import com.orange.entity.vo.oauth.OAuthClientGrantGroupVO;
import com.orange.entity.vo.oauth.OAuthGrantItemVO;
import com.orange.entity.vo.oauth.LoginTicketVO;
import com.orange.entity.vo.oauth.OAuthTokenVO;
import com.orange.entity.vo.oauth.RefreshGrantVO;
import com.orange.entity.vo.oauth.ScopeItemVO;
import com.orange.mapper.oauth.OAuthClientMapper;
import com.orange.mapper.oauth.OAuthGrantMapper;
import com.orange.mapper.oauth.OAuthUserScopeMapper;
import com.orange.mapper.user.UserInfoMapper;
import com.orange.service.OAuthTokenStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * OAuth 令牌服务安全边界测试。
 *
 * <p>Redis Lua 的原子性由集成测试验证；本类验证业务层只有在客户端、grant、回调地址、
 * 密钥和 PKCE 全部通过后才调用原子存储，并验证失败分支不会误删其他客户端令牌。</p>
 */
@ExtendWith(MockitoExtension.class)
class OAuthTokenServiceImplTest {

    private static final String REDIRECT_URI = "https://spa.example.com/oauth/callback";
    private static final String VERIFIER = "a-secure-pkce-verifier-with-sufficient-entropy-1234567890";

    @Mock
    private OAuthClientMapper oauthClientMapper;

    @Mock
    private UserInfoMapper userInfoMapper;

    @Mock
    private OAuthGrantMapper oauthGrantMapper;

    @Mock
    private OAuthUserScopeMapper oauthUserScopeMapper;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private SetOperations<String, String> setOperations;

    @Mock
    private OAuthTokenStore oauthTokenStore;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private OAuthTokenServiceImpl service;

    @BeforeEach
    void setUp() {
        lenient().when(userInfoMapper.selectById(anyLong())).thenReturn(new UserInfo());
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(redisTemplate.opsForSet()).thenReturn(setOperations);
        service = serviceWithPublicOrigin("");
    }

    private OAuthTokenServiceImpl serviceWithPublicOrigin(String publicOrigin) {
        return new OAuthTokenServiceImpl(
                oauthClientMapper, oauthGrantMapper, oauthUserScopeMapper,
                userInfoMapper, redisTemplate, objectMapper, oauthTokenStore,
                new OAuthProperties("admin@example.com", "https://auth.example.com/login",
                        "https://auth.example.com/consent", publicOrigin));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @ParameterizedTest
    @ValueSource(strings = {" user.read ", "gama-data.write", "gama-data.read"})
    void patIssuanceAcceptsOneSelectableScope(String scope) {
        assertEquals(scope.trim(), service.resolveSelfIssuedScope(scope));
    }

    @Test
    void patIssuanceAcceptsMultipleSelectableScopesAndNormalizesThem() {
        assertEquals("user.read,config.read", service.resolveSelfIssuedScope(" user.read, config.read, user.read "));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", " , , ", "all", "unknown.read", "user.read,all", "user.read,unknown.read",
            "arknights-data.read", "endfield-data.read", "arknights-data.write", "endfield-data.write",
            "ak-data.read", "ak-data.write", "ef-data.read", "ef-data.write"})
    void patIssuanceRejectsMissingOrUnavailableScopes(String scope) {
        BusinessException ex = assertThrows(BusinessException.class, () -> service.resolveSelfIssuedScope(scope));
        assertEquals(ResultCode.OAUTH_SCOPE_INVALID.getCode(), ex.getCode());
    }

    @Test
    void unmigratedCustomGrantNeverFallsBackToClientDefaults() {
        OAuthClient client = client("none", "authorization_code", null, 1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        OAuthUserScope custom = new OAuthUserScope();
        custom.setScopes("arknights-data.read");
        when(oauthUserScopeMapper.selectByUidAndClient(9L, "client-1")).thenReturn(custom);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.createAuthorizationCode("client-1", REDIRECT_URI, null, null, null, 9L));
        assertEquals(90003, ex.getCode());
    }

    @Test
    void unauthenticatedAuthorizationUsesLoginPageFromProperties() {
        OAuthClient client = client("none", "authorization_code", null, 1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/oauth2/authorize");
        request.addParameter("response_type", "code");
        String redirect = service.buildAuthorizeRedirectUrl(
                "code", "client-1", REDIRECT_URI, "user.read", "state-1",
                OAuthUtil.pkceS256(VERIFIER), "S256", request);

        assertTrue(redirect.startsWith("https://auth.example.com/login?redirect="));
        assertEquals("http://localhost/oauth2/authorize?response_type=code", loginReturnUrl(redirect));
    }

    private String loginReturnUrl(String login) {
        var outer = UriComponentsBuilder.fromUriString(login).build().getQueryParams();
        return URLDecoder.decode(outer.getFirst("redirect"), StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "POST"})
    void loginRedirectUsesPublicHttpsOriginAndPreservesAuthorizationParameters(String method) {
        service = serviceWithPublicOrigin("https://auth.example.org/");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client("none", "authorization_code", null, 1));
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/oauth2/authorize");
        request.setServerName("internal");
        request.setServerPort(8080);
        LoginTicketRequest params = new LoginTicketRequest("code", "client-1", REDIRECT_URI, "user.read",
                "a+b&c=d", OAuthUtil.pkceS256(VERIFIER), "S256");
        request.addParameter("response_type", params.responseType());
        request.addParameter("client_id", params.clientId());
        request.addParameter("redirect_uri", params.redirectUri());
        request.addParameter("scope", params.scope());
        request.addParameter("state", params.state());
        request.addParameter("code_challenge", params.codeChallenge());
        request.addParameter("code_challenge_method", params.codeChallengeMethod());

        String redirect = loginReturnUrl(authorize(params, request));
        var back = UriComponentsBuilder.fromUriString(redirect).build();
        assertEquals("https://auth.example.org/oauth2/authorize", redirect.split("\\?", 2)[0]);
        assertEquals(request.getParameterMap().keySet(), back.getQueryParams().keySet());
        back.getQueryParams().forEach((key, values) -> assertEquals(List.of(request.getParameter(key)),
                values.stream().map(v -> URLDecoder.decode(v, StandardCharsets.UTF_8)).toList()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://auth.example.org", "https://name@auth.example.org", "/relative",
            "https://auth.example.org/login", "https://auth.example.org?x=1", "https://auth.example.org/#fragment",
            "https://auth.example.org:0", "https://auth.example.org:65536"})
    void invalidPublicOriginIsRejectedAtConfigurationTime(String origin) {
        assertThrows(IllegalArgumentException.class, () -> new OAuthProperties("", "", "", origin));
    }

    @Test
    void consentUsesPageAndExpiryFromProperties() throws Exception {
        OAuthClient client = client("none", "authorization_code", null, 1);
        client.setScopes("user.read,user.profile");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);

        String redirect = service.buildConsentRedirectUrl(
                "client-1", REDIRECT_URI, "user.read", "state-1",
                OAuthUtil.pkceS256(VERIFIER), "S256", 9L);

        String prefix = "https://auth.example.com/consent?pending_id=";
        assertTrue(redirect.startsWith(prefix));
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq(RedisKeyUtil.oauthConsent(redirect.substring(prefix.length()))),
                json.capture(), eq(300L), eq(TimeUnit.SECONDS));
        var record = objectMapper.readTree(json.getValue());
        assertEquals("user.read", record.get("requestedScope").asText());
        assertEquals("user.read,user.profile", record.get("scope").asText());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unchangedConsentUsesRegisteredDefaultsWithoutCreatingCustomScopes(boolean sendsInitialSelection)
            throws Exception {
        OAuthClient client = client("none", "authorization_code", null, 1);
        client.setScopes("user.read,user.profile");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        MockHttpServletRequest request = consentSession(9L);
        String record = consentRecord("user.read").replace("\"scope\":\"user.read\"", "\"scope\":\"user.read,user.profile\"");
        when(valueOperations.get(RedisKeyUtil.oauthConsent("pending-1"))).thenReturn(record);
        when(oauthTokenStore.consumeConsent("pending-1", record, 300L)).thenReturn(true);

        var consentInfo = service.getConsentInfo("pending-1", request);
        assertEquals(List.of("user.read", "user.profile"),
                consentInfo.getScopes().stream().map(ScopeItemVO::getCode).toList());
        assertTrue(consentInfo.getGrantedScopes().isEmpty());
        List<String> scopes = sendsInitialSelection ? List.of("user.profile", "user.read") : null;
        service.confirmAuthorization("pending-1", true, scopes, request);

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(anyString(), json.capture(), eq(300L), eq(TimeUnit.SECONDS));
        assertEquals("user.read,user.profile", objectMapper.readTree(json.getValue()).get("scope").asText());
        verify(oauthUserScopeMapper, never()).upsert(anyLong(), anyString(), anyString());
        verifyNoInteractions(oauthGrantMapper, setOperations);
    }

    @Test
    void changedDefaultsCannotSilentlyReplaceTheDisplayedSelection() {
        OAuthClient client = client("none", "authorization_code", null, 1);
        client.setScopes("user.read,user.profile");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        MockHttpServletRequest request = consentSession(9L);
        when(valueOperations.get(RedisKeyUtil.oauthConsent("pending-1"))).thenReturn(consentRecord("user.read"));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.confirmAuthorization("pending-1", true, null, request));

        assertEquals(ResultCode.OAUTH_CONSENT_INVALID.getCode(), error.getCode());
        verifyNoInteractions(oauthTokenStore, oauthGrantMapper);
    }

    @Test
    void consentCanRetryAnInvalidSelectionAndIssuesTheScopesTheUserApproves() throws Exception {
        MockHttpServletRequest request = consentSession(9L);
        String record = consentRecord("user.read");
        when(valueOperations.get(RedisKeyUtil.oauthConsent("pending-1"))).thenReturn(record);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client("none", "authorization_code", null, 1));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.confirmAuthorization("pending-1", true, List.of("all"), request));
        assertEquals(ResultCode.OAUTH_SCOPE_INVALID.getCode(), error.getCode());
        verifyNoInteractions(oauthTokenStore, oauthUserScopeMapper, oauthGrantMapper, setOperations);
        verify(valueOperations, never()).set(anyString(), anyString(), anyLong(), eq(TimeUnit.SECONDS));

        when(oauthTokenStore.consumeConsent("pending-1", record, 300L)).thenReturn(true, false);
        List<String> selected = List.of("user.read", "user.profile");
        String redirect = service.confirmAuthorization("pending-1", true, selected, request);
        String prefix = REDIRECT_URI + "?code=";
        assertTrue(redirect.startsWith(prefix));
        assertTrue(redirect.endsWith("&state=state-1"));
        String code = redirect.substring(prefix.length(), redirect.indexOf("&state="));

        BusinessException repeated = assertThrows(BusinessException.class,
                () -> service.confirmAuthorization("pending-1", true, selected, request));
        assertEquals(ResultCode.OAUTH_CONSENT_INVALID.getCode(), repeated.getCode());
        verify(oauthUserScopeMapper).upsert(9L, "client-1", "user.read,user.profile");
        verify(oauthGrantMapper).updateScopeByUidAndClient(9L, "client-1", "user.read,user.profile");
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq(RedisKeyUtil.oauthCode(code)), json.capture(), eq(300L), eq(TimeUnit.SECONDS));
        assertEquals("user.read,user.profile", objectMapper.readTree(json.getValue()).get("scope").asText());
        verify(valueOperations, times(1)).set(anyString(), anyString(), anyLong(), eq(TimeUnit.SECONDS));
    }

    @Test
    void consentFromAnotherAccountDoesNotConsumeThePendingRecord() {
        MockHttpServletRequest request = consentSession(10L);
        when(valueOperations.get(RedisKeyUtil.oauthConsent("pending-1"))).thenReturn(consentRecord("user.read"));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.confirmAuthorization("pending-1", true, List.of("user.read"), request));

        assertEquals(ResultCode.NOT_LOGIN.getCode(), error.getCode());
        verifyNoInteractions(oauthTokenStore, oauthClientMapper, oauthUserScopeMapper, oauthGrantMapper);
    }

    @ParameterizedTest
    @ValueSource(strings = {"scope", "requestedScope"})
    void rejectsPendingLegacyScopesEvenWhenNewSelectionIsValid(String field) {
        MockHttpServletRequest request = consentSession(9L);
        String record = consentRecord("user.read").replace("\"" + field + "\":\"user.read\"",
                "\"" + field + "\":\"endfield-data.read\"");
        when(valueOperations.get(RedisKeyUtil.oauthConsent("pending-1"))).thenReturn(record);
        assertEquals(90011, assertThrows(BusinessException.class,
                () -> service.confirmAuthorization("pending-1", true, List.of("user.read"), request)).getCode());
        verifyNoInteractions(oauthTokenStore, oauthClientMapper, oauthUserScopeMapper, oauthGrantMapper);
    }

    @Test
    void consentStillRejectsAnInvalidApplicationRequestBeforeConsumption() {
        MockHttpServletRequest request = consentSession(9L);
        when(valueOperations.get(RedisKeyUtil.oauthConsent("pending-1"))).thenReturn(consentRecord("config.read"));
        when(oauthClientMapper.selectById("client-1")).thenReturn(client("none", "authorization_code", null, 1));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.confirmAuthorization("pending-1", true, List.of("user.read"), request));

        assertEquals(ResultCode.OAUTH_SCOPE_INVALID.getCode(), error.getCode());
        verifyNoInteractions(oauthTokenStore, oauthUserScopeMapper, oauthGrantMapper);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void consentWithOmittedSelectionKeepsExistingUserScopes(boolean legacyRecord) throws Exception {
        MockHttpServletRequest request = consentSession(9L);
        String record = consentRecord("user.read").replace("\"scope\":\"user.read\"", "\"scope\":\"user.profile\"");
        if (legacyRecord) {
            record = record.replace("\"requestedScope\":\"user.read\",", "");
        }
        when(valueOperations.get(RedisKeyUtil.oauthConsent("pending-1"))).thenReturn(record);
        when(oauthTokenStore.consumeConsent("pending-1", record, 300L)).thenReturn(true);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client("none", "authorization_code", null, 1));
        OAuthUserScope custom = new OAuthUserScope();
        custom.setScopes("user.profile");
        when(oauthUserScopeMapper.selectByUidAndClient(9L, "client-1")).thenReturn(custom);

        service.confirmAuthorization("pending-1", true, null, request);

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(anyString(), json.capture(), eq(300L), eq(TimeUnit.SECONDS));
        assertEquals("user.profile", objectMapper.readTree(json.getValue()).get("scope").asText());
        verify(oauthUserScopeMapper, never()).upsert(anyLong(), anyString(), anyString());
        verifyNoInteractions(oauthGrantMapper);
    }

    private MockHttpServletRequest consentSession(long uid) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer session-1");
        when(valueOperations.get(RedisKeyUtil.token("session-1"))).thenReturn("{\"uid\":" + uid + "}");
        return request;
    }

    private String consentRecord(String requestedScope) {
        return """
                {"uid":9,"clientId":"client-1","redirectUri":"%s","requestedScope":"%s","scope":"user.read",
                 "state":"state-1","codeChallenge":"%s","codeChallengeMethod":"S256"}
                """.formatted(REDIRECT_URI, requestedScope, OAuthUtil.pkceS256(VERIFIER));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void temporarySessionEndsWhenAuthorizationFinishes(boolean consent) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer temporary");
        String key = RedisKeyUtil.token("temporary");
        when(valueOperations.get(key)).thenReturn("{\"uid\":9,\"oauthTemporary\":true}");
        OAuthClient client = client("none", "authorization_code", null, 1);
        client.setRequireAuthConsent(consent ? 1 : 0);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        assertTrue(authorize(ticketParams(), request).startsWith("https://auth.example.com/login?redirect="));
        LoginTicketVO ticket = service.createLoginTicket(ticketParams(), request);
        assertEquals(consent, objectMapper.valueToTree(ticket).get("requires_consent").asBoolean());
        if (consent) {
            verify(redisTemplate, never()).delete(key);
            String record = consentRecord("user.read");
            when(valueOperations.get(RedisKeyUtil.oauthConsent("pending-1"))).thenReturn(record);
            when(oauthTokenStore.consumeConsent("pending-1", record, 300L)).thenReturn(true);
            assertTrue(service.confirmAuthorization("pending-1", false, null, request).contains("access_denied"));
        }
        verify(redisTemplate).delete(key);
        verify(setOperations).remove(RedisKeyUtil.uidSession(9L), "temporary");
    }

    private LoginTicketRequest ticketParams() {
        return new LoginTicketRequest("code", "client-1", REDIRECT_URI, "user.read", "state-1",
                OAuthUtil.pkceS256(VERIFIER), "S256");
    }

    private String issueTicket() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer session-1");
        when(valueOperations.get(RedisKeyUtil.token("session-1"))).thenReturn("{\"uid\":9}");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client("none", "authorization_code", null, 1));
        LoginTicketVO ticket = service.createLoginTicket(ticketParams(), request);
        assertEquals(300L, ticket.getExpiresIn());
        verify(redisTemplate, never()).delete(RedisKeyUtil.token("session-1"));
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        String key = RedisKeyUtil.oauthTicket(ticket.getTicket());
        verify(valueOperations).set(eq(key), json.capture(), eq(300L), eq(TimeUnit.SECONDS));
        when(valueOperations.get(key)).thenReturn(json.getValue());
        return ticket.getTicket();
    }

    private String authorize(LoginTicketRequest p, MockHttpServletRequest request) {
        return service.buildAuthorizeRedirectUrl(p.responseType(), p.clientId(), p.redirectUri(), p.scope(),
                p.state(), p.codeChallenge(), p.codeChallengeMethod(), request);
    }

    @ParameterizedTest
    @ValueSource(strings = {"tcl_ticket", "uc_ticket"})
    void eitherTicketParameterConsumesBoundTicketOnce(String parameter) {
        String ticket = issueTicket();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addParameter(parameter, ticket);
        when(valueOperations.setIfAbsent(RedisKeyUtil.oauthTicketUsed(ticket), "1", 300L, TimeUnit.SECONDS))
                .thenReturn(true, false);
        assertTrue(authorize(ticketParams(), request).startsWith(REDIRECT_URI + "?code="));
        BusinessException repeat = assertThrows(BusinessException.class, () -> authorize(ticketParams(), request));
        assertEquals(ResultCode.OAUTH_TICKET_INVALID.getCode(), repeat.getCode());
        verify(redisTemplate, times(1)).delete(RedisKeyUtil.oauthTicket(ticket));
    }

    @ParameterizedTest
    @ValueSource(strings = {"client_id", "redirect_uri", "scope", "state", "code_challenge", "code_challenge_method"})
    void ticketRequiresOriginalAuthorization(String field) throws Exception {
        String ticket = issueTicket();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addParameter("tcl_ticket", ticket);
        request.addHeader("Authorization", "Bearer session-1");
        com.fasterxml.jackson.databind.node.ObjectNode params = objectMapper.valueToTree(ticketParams());
        assertTrue(params.has(field));
        params.put(field, "other");
        if (field.equals("client_id") || field.equals("redirect_uri")) {
            OAuthClient valid = client("none", "authorization_code", null, 1);
            valid.setRedirectUris(REDIRECT_URI + ",other");
            when(oauthClientMapper.selectById(params.get("client_id").asText())).thenReturn(valid);
        }
        LoginTicketRequest changed = objectMapper.treeToValue(params, LoginTicketRequest.class);
        BusinessException error = assertThrows(BusinessException.class, () -> authorize(changed, request));
        assertEquals(ResultCode.OAUTH_TICKET_INVALID.getCode(), error.getCode());
        verify(redisTemplate, never()).delete(RedisKeyUtil.oauthTicket(ticket));
    }

    @Test
    void ticketCannotIssueAnotherTicketOrUseUnboundRecords() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addParameter("tcl_ticket", "old-ticket");
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.createLoginTicket(ticketParams(), request));
        assertEquals(ResultCode.NOT_LOGIN.getCode(), error.getCode());
        when(oauthClientMapper.selectById("client-1")).thenReturn(client("none", "authorization_code", null, 1));
        when(valueOperations.get("tcl:oauth:ticket:old-ticket")).thenReturn("{\"uid\":9}", null);
        for (int attempt = 0; attempt < 2; attempt++) {
            BusinessException invalid = assertThrows(BusinessException.class, () -> authorize(ticketParams(), request));
            assertEquals(ResultCode.OAUTH_TICKET_INVALID.getCode(), invalid.getCode());
        }
        verify(valueOperations, never()).get("uc:oauth:ticket:old-ticket");
    }

    @ParameterizedTest
    @ValueSource(strings = {"arknights-data.read", "arknights-data.write", "endfield-data.read", "endfield-data.write",
            "ak-data.read", "ak-data.write", "ef-data.read", "ef-data.write"})
    void retiredPermissionExpiresTheEntireAccessTokenWithoutDeletingIt(String retired) throws Exception {
        String key = RedisKeyUtil.oauthAccess("old-access");
        when(valueOperations.get(key)).thenReturn(accessTokenJson("client-1")
                .replace("user.read", "user.read, " + retired + " ,gama-data.write"));
        var interceptor = new OAuthAuthInterceptor(new OAuthTokenResolver(redisTemplate, objectMapper));
        var request = new MockHttpServletRequest("GET", "/oauth2/userinfo");
        request.addHeader("Authorization", "Bearer old-access");
        assertEquals(80001, assertThrows(BusinessException.class,
                () -> interceptor.preHandle(request, null, null)).getCode());
        assertEquals(90009, assertThrows(BusinessException.class,
                () -> service.resolveAccessToken("old-access")).getCode());
        verify(redisTemplate, never()).delete(key);
        verify(valueOperations, never()).set(anyString(), anyString(), anyLong(), any());
    }

    @Test
    void currentAccessTokenContinuesToWork() throws Exception {
        String scope = "user.read,gama-data.read";
        when(valueOperations.get(RedisKeyUtil.oauthAccess("current"))).thenReturn(
                accessTokenJson("client-1").replace("user.read", scope));
        var interceptor = new OAuthAuthInterceptor(new OAuthTokenResolver(redisTemplate, objectMapper));
        var request = new MockHttpServletRequest("GET", "/oauth2/userinfo");
        request.addHeader("Authorization", "Bearer current");
        assertTrue(interceptor.preHandle(request, null, null));
        assertEquals(scope, UserContext.getScope());
        assertEquals(scope, service.resolveAccessToken("current").getScope());
    }

    @Test
    void scopeSyncNeverRevivesRetiredAccessOrRefreshTokens() throws Exception {
        String access = RedisKeyUtil.oauthAccess("one");
        String refresh = RedisKeyUtil.oauthRefresh("two");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client("none", "authorization_code", null, 1));
        when(setOperations.members(RedisKeyUtil.uidOauth(9L))).thenReturn(Set.of("access:one", "refresh:two"));
        when(valueOperations.get(access)).thenReturn(accessTokenJson("client-1")
                .replace("user.read", "arknights-data.read"));
        when(valueOperations.get(refresh)).thenReturn(refreshTokenJson("client-1")
                .replace("user.read", "user.read,endfield-data.write"));
        service.grantUserScopes(9L, "client-1", List.of("gama-data.read"));
        verify(redisTemplate, never()).getExpire(anyString(), eq(TimeUnit.SECONDS));
        verify(valueOperations, never()).set(anyString(), anyString(), anyLong(), any());
    }

    @Test
    void oldGameScopeCannotBeReissuedByCodeOrRefresh() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        String code = authorizationCodeJson(VERIFIER).replace("user.read", "arknights-data.write");
        when(oauthTokenStore.readAuthorizationCode("old-code")).thenReturn(code);
        when(oauthTokenStore.readRefreshToken("old-refresh"))
                .thenReturn(refreshTokenJson("client-1").replace("user.read", "user.read,endfield-data.read"));

        assertEquals(90004, assertThrows(BusinessException.class, () -> service.exchangeToken(
                "client-1", null, "old-code", REDIRECT_URI, VERIFIER)).getCode());
        assertEquals(90009, assertThrows(BusinessException.class,
                () -> service.refreshToken("client-1", null, "old-refresh")).getCode());
        assertEquals(90009, assertThrows(BusinessException.class,
                () -> service.resolveRefreshToken("old-refresh")).getCode());
        verify(oauthTokenStore, never()).consumeAuthorizationCode(anyString(), anyString(), anyLong());
        verify(valueOperations, never()).set(anyString(), anyString(), anyLong(), any());
        verify(oauthTokenStore, never()).issueAccessFromRefresh(any());
        verify(oauthTokenStore, never()).rotateRefresh(any());
    }

    @Test
    void cannotRequestRetiredScopesEvenWithAll() {
        var client = client("client_secret_post", "authorization_code", "secret", 0);
        client.setScopes("all");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        assertEquals(90003, assertThrows(BusinessException.class, () -> service.createAuthorizationCode(
                "client-1", REDIRECT_URI, "arknights-data.read", null, null, 9L)).getCode());
        assertEquals(90003, assertThrows(BusinessException.class, () ->
                service.revokeUserScopes(9L, "client-1", List.of("endfield-data.read"))).getCode());
        verifyNoInteractions(oauthUserScopeMapper, oauthGrantMapper);
    }

    @Test
    void publicClientExchangesCodeWithoutSecret() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        prepareAuthorizationCode(client, "code-1", VERIFIER);

        OAuthTokenVO token = service.exchangeToken("client-1", null, "code-1", REDIRECT_URI, VERIFIER);

        assertNotNull(token.getAccessToken());
        assertNotNull(token.getRefreshToken());
        verify(oauthTokenStore).consumeAuthorizationCode("code-1", authorizationCodeJson(VERIFIER), 300L);
    }

    @Test
    void wrongPkceDoesNotConsumeAuthorizationCode() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        prepareAuthorizationCode(client, "code-1", VERIFIER);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.exchangeToken("client-1", null, "code-1", REDIRECT_URI, "wrong-verifier"));

        assertEquals(ResultCode.OAUTH_PKCE_INVALID.getCode(), exception.getCode());
        verify(oauthTokenStore, never()).consumeAuthorizationCode(anyString(), anyString(), anyLong());
    }

    @Test
    void publicClientWithResidualSecretIsRejected() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", "stale-secret", 1);
        prepareAuthorizationCode(client, "code-1", VERIFIER);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.exchangeToken("client-1", null, "code-1", REDIRECT_URI, VERIFIER));

        assertEquals(ResultCode.OAUTH_CLIENT_INVALID.getCode(), exception.getCode());
        verify(oauthTokenStore, never()).consumeAuthorizationCode(anyString(), anyString(), anyLong());
    }

    @Test
    void confidentialClientRequiresCorrectSecret() throws Exception {
        String encodedSecret = new BCryptPasswordEncoder().encode("correct-secret");
        OAuthClient client = client("client_secret_post", "authorization_code,refresh_token", encodedSecret, 0);
        prepareAuthorizationCode(client, "code-1", null);

        BusinessException missing = assertThrows(BusinessException.class,
                () -> service.exchangeToken("client-1", null, "code-1", REDIRECT_URI, null));
        assertEquals(ResultCode.OAUTH_SECRET_INVALID.getCode(), missing.getCode());

        OAuthTokenVO token = service.exchangeToken(
                "client-1", "correct-secret", "code-1", REDIRECT_URI, null);
        assertNotNull(token.getAccessToken());
    }

    @Test
    void authorizationCodeGrantMustBeRegistered() {
        OAuthClient client = client("none", "refresh_token", null, 1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.createAuthorizationCode(
                        "client-1", REDIRECT_URI, null, OAuthUtil.pkceS256(VERIFIER), "S256", 9L));

        assertEquals(ResultCode.OAUTH_GRANT_INVALID.getCode(), exception.getCode());
        verify(valueOperations, never()).set(anyString(), anyString(), anyLong(), any());
    }

    @Test
    void clientCannotAuthorizeBeforeAdminApproval() {
        OAuthClient client = client("none", "authorization_code", null, 1);
        client.setAdminApproved(0);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.createAuthorizationCode(
                        "client-1", REDIRECT_URI, null, OAuthUtil.pkceS256(VERIFIER), "S256", 9L));

        assertEquals(ResultCode.OAUTH_CLIENT_BANNED.getCode(), exception.getCode());
        verify(valueOperations, never()).set(anyString(), anyString(), anyLong(), any());
    }

    @Test
    void clientWithoutRefreshGrantReceivesAccessTokenOnly() throws Exception {
        OAuthClient client = client("none", "authorization_code", null, 1);
        prepareAuthorizationCode(client, "code-1", VERIFIER);

        OAuthTokenVO token = service.exchangeToken("client-1", null, "code-1", REDIRECT_URI, VERIFIER);

        assertNotNull(token.getAccessToken());
        assertNull(token.getRefreshToken());
        ArgumentCaptor<String> stored = ArgumentCaptor.forClass(String.class);
        String key = RedisKeyUtil.oauthAccess(token.getAccessToken());
        verify(valueOperations).set(eq(key), stored.capture(), eq(7200L), eq(TimeUnit.SECONDS));
        String member = "access:" + token.getAccessToken();
        verify(setOperations).add(RedisKeyUtil.uidOauth(9L), member);
        mockIndex(member, stored.getValue(), 7200000L);
        when(oauthClientMapper.selectBatchIds(Set.of("client-1"))).thenReturn(List.of(client));
        var group = service.listUserGrants(9L).get(0);
        assertEquals("client-1", group.getClientId());
        OAuthGrantItemVO item = group.getGrants().get(0);
        assertFalse(item.isRefreshable());
        assertNull(item.getRefreshExpiresInSeconds());
        assertEquals(7200L, item.getExpiresInSeconds());
        assertNotNull(item.getCreatedAt());
        when(valueOperations.get(key)).thenReturn(stored.getValue());
        service.revokeClientAuthorization(9L, "client-1");
        verify(redisTemplate).delete(key);
        verify(setOperations).remove(RedisKeyUtil.uidOauth(9L), member);
        when(setOperations.members(RedisKeyUtil.uidOauth(9L))).thenReturn(Set.of());
        assertTrue(service.listUserGrants(9L).isEmpty());
    }

    @Test
    void refreshGrantMustBeRegistered() throws Exception {
        OAuthClient client = client("none", "authorization_code", null, 1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        when(oauthTokenStore.readRefreshToken("refresh-1")).thenReturn(refreshTokenJson("client-1"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.refreshToken("client-1", null, "refresh-1"));

        assertEquals(ResultCode.OAUTH_GRANT_INVALID.getCode(), exception.getCode());
        verify(oauthTokenStore, never()).issueAccessFromRefresh(any());
    }

    @Test
    void refreshFailsWhenRefreshTokenWasRevoked() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        when(oauthTokenStore.readRefreshToken("refresh-1")).thenReturn(refreshTokenJson("client-1"));
        when(oauthTokenStore.issueAccessFromRefresh(any())).thenReturn(false);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.refreshToken("client-1", null, "refresh-1"));

        assertEquals(ResultCode.OAUTH_TOKEN_INVALID.getCode(), exception.getCode());
    }

    @Test
    void successfulRefreshIssuesAccessOnly() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        String oldJson = refreshTokenJson("client-1");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        when(oauthTokenStore.readRefreshToken("refresh-1")).thenReturn(oldJson);
        when(oauthTokenStore.issueAccessFromRefresh(any())).thenReturn(true);

        OAuthTokenVO token = service.refreshToken("client-1", null, "refresh-1");

        assertNotNull(token.getAccessToken());
        // 固定凭证：refresh_token 不换发、scope 不变，响应均不返回这两个字段
        assertNull(token.getRefreshToken());
        assertNull(token.getScope());
        ArgumentCaptor<OAuthTokenStore.RefreshAccessRequest> captor =
                ArgumentCaptor.forClass(OAuthTokenStore.RefreshAccessRequest.class);
        verify(oauthTokenStore).issueAccessFromRefresh(captor.capture());
        OAuthTokenStore.RefreshAccessRequest request = captor.getValue();
        assertEquals("refresh-1", request.oldRefreshToken());
        assertEquals(oldJson, request.expectedOldRefreshJson());
        assertEquals(9L, request.uid());
        assertEquals(7200L, request.accessTtlSeconds());
    }

    @Test
    void rotationEnabledRefreshIssuesNewRefreshToken() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        client.setRotateRefreshToken(1);
        String oldJson = refreshTokenJson("client-1", "family-1");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        when(oauthTokenStore.readRefreshToken("refresh-1")).thenReturn(oldJson);
        when(oauthTokenStore.rotateRefresh(any())).thenReturn(OAuthTokenStore.ROTATE_SUCCESS);

        OAuthTokenVO token = service.refreshToken("client-1", null, "refresh-1");

        // 轮转模式必须换发新的 refresh_token，且响应不额外携带 scope
        assertNotNull(token.getAccessToken());
        assertNotNull(token.getRefreshToken());
        assertNull(token.getScope());
        ArgumentCaptor<OAuthTokenStore.RotateRefreshRequest> captor =
                ArgumentCaptor.forClass(OAuthTokenStore.RotateRefreshRequest.class);
        verify(oauthTokenStore).rotateRefresh(captor.capture());
        OAuthTokenStore.RotateRefreshRequest request = captor.getValue();
        assertEquals("refresh-1", request.oldRefreshToken());
        assertEquals(oldJson, request.expectedOldRefreshJson());
        assertEquals("family-1", request.familyId());
        assertEquals(9L, request.uid());
        assertEquals(60L, request.graceTtlSeconds());
        assertEquals(7776000L, request.refreshTtlSeconds());
        // 台账沿用同一条记录：只把摘要替换为新值并补写家族标识
        verify(oauthGrantMapper).rotateTokenHash(anyString(), anyString(), eq("family-1"));
    }

    @Test
    void rotationRetriesOnceWithFreshSnapshotWhenRecordChanged() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        client.setRotateRefreshToken(1);
        String staleJson = refreshTokenJson("client-1", "family-1");
        // 记录在只读校验后被其他流程改写（如用户调整授权范围）：重读会拿到新内容
        String latestJson = "{\"uid\":9,\"clientId\":\"client-1\",\"scope\":\"user.read,user.profile\","
                + "\"familyId\":\"family-1\"}";
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        when(oauthTokenStore.readRefreshToken("refresh-1")).thenReturn(staleJson, latestJson);
        when(oauthTokenStore.rotateRefresh(any()))
                .thenReturn(OAuthTokenStore.ROTATE_STALE)
                .thenReturn(OAuthTokenStore.ROTATE_SUCCESS);

        OAuthTokenVO token = service.refreshToken("client-1", null, "refresh-1");

        // 用新快照重试一次即可成功，不能把范围同步误判成凭证泄露
        assertNotNull(token.getRefreshToken());
        ArgumentCaptor<OAuthTokenStore.RotateRefreshRequest> captor =
                ArgumentCaptor.forClass(OAuthTokenStore.RotateRefreshRequest.class);
        verify(oauthTokenStore, times(2)).rotateRefresh(captor.capture());
        assertEquals(staleJson, captor.getAllValues().get(0).expectedOldRefreshJson());
        assertEquals(latestJson, captor.getAllValues().get(1).expectedOldRefreshJson());
    }

    @Test
    void rotationWithoutTombstoneStillReportsInvalidToken() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        client.setRotateRefreshToken(1);
        String oldJson = refreshTokenJson("client-1", null);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        when(oauthTokenStore.readRefreshToken("refresh-1")).thenReturn(oldJson);
        // 快照不一致且线上记录未变：不重试，直接进入重放判定
        when(oauthTokenStore.rotateRefresh(any())).thenReturn(OAuthTokenStore.ROTATE_STALE);
        when(valueOperations.get(RedisKeyUtil.oauthRefreshUsed("refresh-1"))).thenReturn(null);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.refreshToken("client-1", null, "refresh-1"));

        assertEquals(ResultCode.OAUTH_TOKEN_INVALID.getCode(), exception.getCode());
        // 无轮转墓碑时与改造前一致：只报无效，不触发任何整族吊销
        verify(oauthGrantMapper, never()).markRevokedByFamily(anyString());
    }

    @Test
    void replayWithinGraceReturnsSameIssuedRefreshToken() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        client.setRotateRefreshToken(1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        // 旧凭证已不在（刚被轮转）：直接进入重放判定
        when(oauthTokenStore.readRefreshToken("refresh-1")).thenReturn(null);
        String tombstone = "{\"familyId\":\"family-1\",\"clientId\":\"client-1\",\"uid\":9,\"rotatedAt\":"
                + (System.currentTimeMillis() / 1000) + "}";
        when(valueOperations.get(RedisKeyUtil.oauthRefreshUsed("refresh-1"))).thenReturn(tombstone);
        when(valueOperations.get(RedisKeyUtil.oauthRefreshNext("refresh-1"))).thenReturn("refresh-2");
        when(oauthTokenStore.readRefreshToken("refresh-2")).thenReturn(refreshTokenJson("client-1", "family-1"));

        OAuthTokenVO token = service.refreshToken("client-1", null, "refresh-1");

        // 宽限期内重放旧凭证：补签 access，并原样返回上次换发的新 refresh
        assertNotNull(token.getAccessToken());
        assertEquals("refresh-2", token.getRefreshToken());
        verify(oauthGrantMapper, never()).markRevokedByFamily(anyString());
    }

    @Test
    void graceReplayDoesNotReissueRetiredGameScopes() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        client.setRotateRefreshToken(1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        String tombstone = "{\"familyId\":\"family-1\",\"clientId\":\"client-1\",\"uid\":9,\"rotatedAt\":"
                + (System.currentTimeMillis() / 1000) + "}";
        when(oauthTokenStore.readRefreshToken("first")).thenReturn(null);
        when(valueOperations.get(RedisKeyUtil.oauthRefreshUsed("first"))).thenReturn(tombstone);
        when(valueOperations.get(RedisKeyUtil.oauthRefreshNext("first"))).thenReturn("next");
        when(oauthTokenStore.readRefreshToken("next")).thenReturn(refreshTokenJson("client-1", "family-1")
                .replace("user.read", "endfield-data.read"));
        assertEquals(90009, assertThrows(BusinessException.class,
                () -> service.refreshToken("client-1", null, "first")).getCode());
        verify(valueOperations, never()).set(anyString(), anyString(), anyLong(), any());
    }

    @Test
    void replayBeyondGraceRevokesWholeTokenFamily() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        client.setRotateRefreshToken(1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        when(oauthTokenStore.readRefreshToken("refresh-1")).thenReturn(null);
        String tombstone = "{\"familyId\":\"family-1\",\"clientId\":\"client-1\",\"uid\":9,\"rotatedAt\":"
                + (System.currentTimeMillis() / 1000 - 3600) + "}";
        when(valueOperations.get(RedisKeyUtil.oauthRefreshUsed("refresh-1"))).thenReturn(tombstone);
        // 幂等副本已过期：宽限期外再次使用旧值即判定泄露
        when(valueOperations.get(RedisKeyUtil.oauthRefreshNext("refresh-1"))).thenReturn(null);
        when(setOperations.members(RedisKeyUtil.oauthFamily("family-1")))
                .thenReturn(Set.of("refresh:refresh-2", "access:access-1"));

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.refreshToken("client-1", null, "refresh-1"));

        assertEquals(ResultCode.OAUTH_TOKEN_INVALID.getCode(), exception.getCode());
        // 台账先按家族置吊销，「我的授权」列表立即收敛
        verify(oauthGrantMapper).markRevokedByFamily("family-1");
        // 再按家族索引删除同族令牌并摘除反向索引成员
        verify(redisTemplate).delete(RedisKeyUtil.oauthRefresh("refresh-2"));
        verify(redisTemplate).delete(RedisKeyUtil.oauthAccess("access-1"));
        verify(setOperations).remove(RedisKeyUtil.uidOauth(9L), "refresh:refresh-2");
        verify(redisTemplate).delete(RedisKeyUtil.oauthFamily("family-1"));
    }

    @Test
    void tombstoneOfAnotherClientDoesNotTriggerRevocation() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        client.setRotateRefreshToken(1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        when(oauthTokenStore.readRefreshToken("refresh-1")).thenReturn(null);
        String tombstone = "{\"familyId\":\"family-1\",\"clientId\":\"other-client\",\"uid\":9,\"rotatedAt\":"
                + (System.currentTimeMillis() / 1000 - 3600) + "}";
        when(valueOperations.get(RedisKeyUtil.oauthRefreshUsed("refresh-1"))).thenReturn(tombstone);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.refreshToken("client-1", null, "refresh-1"));

        // 跨客户端探测既不泄露判定结果，也不做任何吊销
        assertEquals(ResultCode.OAUTH_TOKEN_INVALID.getCode(), exception.getCode());
        verify(oauthGrantMapper, never()).markRevokedByFamily(anyString());
        verify(redisTemplate, never()).delete(anyString());
    }

    @Test
    void rotationEnabledIssuanceWritesFamilyIdToGrant() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        client.setRotateRefreshToken(1);
        prepareAuthorizationCode(client, "code-1", VERIFIER);

        service.exchangeToken("client-1", null, "code-1", REDIRECT_URI, VERIFIER);

        // 开启轮转的客户端在签发时即写入家族标识，供后续按族吊销
        ArgumentCaptor<OAuthGrant> captor = ArgumentCaptor.forClass(OAuthGrant.class);
        verify(oauthGrantMapper).insert(captor.capture());
        assertNotNull(captor.getValue().getFamilyId());
    }

    @Test
    void cannotRevokeAnotherClientsToken() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        when(valueOperations.get(RedisKeyUtil.oauthAccess("foreign-token")))
                .thenReturn(accessTokenJson("other-client"));
        when(valueOperations.get(RedisKeyUtil.oauthRefresh("foreign-token"))).thenReturn(null);

        service.revokeToken("client-1", null, "foreign-token");

        verify(redisTemplate, never()).delete(anyString());
        verify(setOperations, never()).remove(anyString(), any());
    }

    @Test
    void listUserGrantsGroupsByClient() throws Exception {
        RefreshGrantVO client1New = grant("client-1", "应用甲", "user.read,user.profile", 7200L);
        client1New.setCreatedAt(LocalDateTime.of(2026, 9, 2, 10, 0));
        RefreshGrantVO client1Old = grant("client-1", "应用甲", "user.read", 3600L);
        client1Old.setCreatedAt(LocalDateTime.of(2026, 9, 1, 10, 0));
        RefreshGrantVO client2 = grant("client-2", "应用乙", "user.read", 100L);
        client2.setCreatedAt(LocalDateTime.of(2026, 9, 3, 10, 0));
        client1New.setTokenHash(SignUtil.sha256("new"));
        client1Old.setTokenHash(SignUtil.sha256("old"));
        client2.setTokenHash(SignUtil.sha256("two"));
        mockIndex("refresh:old", refreshTokenJson("client-1"), 3600000L,
                "refresh:new", refreshTokenJson("client-1").replace("user.read", "user.read,user.profile"), 7200000L,
                "access:paired", accessTokenJson("client-1"), 50000L,
                "refresh:two", refreshTokenJson("client-2"), 100000L);
        OAuthClient a = client("none", "authorization_code,refresh_token", null, 1);
        a.setClientName("应用甲");
        OAuthClient b = client("none", "authorization_code", null, 1);
        b.setId("client-2");
        b.setClientName("应用乙");
        when(oauthClientMapper.selectBatchIds(Set.of("client-1", "client-2"))).thenReturn(List.of(a, b));
        when(oauthGrantMapper.selectValidGrants(9L))
                .thenReturn(List.of(client2, client1New, client1Old));

        List<OAuthClientGrantGroupVO> groups = service.listUserGrants(9L);

        assertEquals(2, groups.size());
        // 组序 = 该应用最近一次授权的时间倒序（client-2 在 client-1 之前）
        OAuthClientGrantGroupVO firstGroup = groups.get(0);
        assertEquals("client-2", firstGroup.getClientId());
        assertEquals("应用乙", firstGroup.getClientName());
        assertEquals(1, firstGroup.getGrants().size());
        assertFalse(firstGroup.getGrants().get(0).isRefreshable());

        OAuthClientGrantGroupVO secondGroup = groups.get(1);
        assertEquals("client-1", secondGroup.getClientId());
        assertEquals("应用甲", secondGroup.getClientName());
        assertEquals(2, secondGroup.getGrants().size());
        // 组内条目保持时间倒序，且不再重复携带 client 维度字段
        OAuthGrantItemVO newest = secondGroup.getGrants().get(0);
        assertTrue(newest.isRefreshable());
        assertEquals("user.read,user.profile", newest.getScope());
        assertEquals(LocalDateTime.of(2026, 9, 2, 10, 0), newest.getCreatedAt());
        assertEquals(7200L, newest.getExpiresInSeconds());
        OAuthGrantItemVO oldest = secondGroup.getGrants().get(1);
        assertEquals("user.read", oldest.getScope());
        assertEquals(3600L, oldest.getExpiresInSeconds());
    }

    /** 每三项是反向索引成员、记录和毫秒 TTL。保留 Redis 管线内的空值位置。 */
    private void mockIndex(Object... entries) {
        Set<String> members = new LinkedHashSet<>();
        List<Object> results = new ArrayList<>();
        for (int i = 0; i < entries.length; i += 3) {
            members.add((String) entries[i]);
            results.add(entries[i + 1]);
            results.add(entries[i + 2]);
        }
        when(setOperations.members(RedisKeyUtil.uidOauth(9L))).thenReturn(members);
        when(redisTemplate.executePipelined(any(RedisCallback.class))).thenReturn(results);
    }

    @Test
    void listReadsPairedRedisValuesAndTtlInBoundedBatches() throws Exception {
        var members = new LinkedHashSet<String>();
        members.add("unrelated");
        for (int i = 0; i < 201; i++) members.add("access:sample-" + i);
        when(setOperations.members(RedisKeyUtil.uidOauth(9L))).thenReturn(members);
        RedisConnection connection = mock(RedisConnection.class, RETURNS_DEEP_STUBS);
        List<Object> replies = new ArrayList<>();
        String json = accessTokenJson("client-1");
        when(connection.stringCommands().get(any(byte[].class))).thenAnswer(call -> {
            byte[] key = call.getArgument(0);
            replies.add(new String(key, StandardCharsets.UTF_8).equals(RedisKeyUtil.oauthAccess("sample-200"))
                    ? json : null);
            return null;
        });
        when(connection.keyCommands().pTtl(any(byte[].class))).thenAnswer(call -> {
            replies.add(4500L);
            return null;
        });
        when(redisTemplate.executePipelined(any(RedisCallback.class))).thenAnswer(call -> {
            RedisCallback<?> callback = call.getArgument(0);
            replies.clear();
            callback.doInRedis(connection);
            assertTrue(replies.size() <= 400);
            return replies;
        });
        var items = service.listUserGrants(9L).get(0).getGrants();
        assertEquals(1, items.size());
        assertEquals(5L, items.get(0).getExpiresInSeconds());
        assertNull(items.get(0).getCreatedAt());
        verify(redisTemplate, times(2)).executePipelined(any(RedisCallback.class));
    }

    @Test
    void repeatedConsentAndRefreshHaveDifferentCountingRules() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        when(oauthClientMapper.selectBatchIds(Set.of("client-1"))).thenReturn(List.of(client));
        String original = grantRecord("one", "2026-09-01T12:00:00");
        String second = grantRecord("two", "2026-09-03T12:00:00");
        mockIndex("access:first", original, 12000L, "access:renewed", original, 80000L,
                "refresh:live", original, 50000L, "access:second", second, 1001L);
        var groups = service.listUserGrants(9L);
        assertEquals(1, groups.size());
        var items = groups.get(0).getGrants();
        assertEquals(2, items.size());
        assertFalse(items.get(0).isRefreshable());
        assertEquals(2L, items.get(0).getExpiresInSeconds());
        assertTrue(items.get(1).isRefreshable());
        assertEquals(50L, items.get(1).getRefreshExpiresInSeconds());
        assertEquals(80L, items.get(1).getExpiresInSeconds());
        String response = objectMapper.copy().findAndRegisterModules().writeValueAsString(groups);
        assertFalse(response.contains("grantId") || response.contains("tokenHash") || response.contains("access:"));
        mockIndex("access:first", null, -2L, "refresh:live", null, -2L, "access:renewed", original, 3000L);
        var remaining = service.listUserGrants(9L).get(0).getGrants();
        assertEquals(1, remaining.size());
        assertFalse(remaining.get(0).isRefreshable());
        mockIndex("access:renewed", null, -2L);
        assertTrue(service.listUserGrants(9L).isEmpty());
    }

    private String grantRecord(String id, String time) throws Exception {
        return objectMapper.writeValueAsString(Map.of("uid", 9, "clientId", "client-1",
                "scope", "user.read", "grantId", id, "grantedAt", time));
    }

    @Test
    void emptyOrInvalidIndexCannotExposeOtherUsersOrReviveRevokedGrants() throws Exception {
        String other = accessTokenJson("client-1").replace("\"uid\":9", "\"uid\":10");
        String retired = accessTokenJson("client-1").replace("user.read", "arknights-data.read");
        mockIndex("access:other", other, 3000L, "refresh:dead", null, -2L,
                "access:bad", "{", 3000L, "access:old", retired, 3000L);
        assertTrue(service.listUserGrants(9L).isEmpty());
        verifyNoInteractions(oauthGrantMapper, oauthClientMapper);
        when(valueOperations.get(RedisKeyUtil.oauthAccess("other"))).thenReturn(other);
        service.revokeClientAuthorization(9L, "client-1");
        verify(redisTemplate, never()).delete(RedisKeyUtil.oauthAccess("other"));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void refreshKeepsGrantIdentityAndOriginalTime(int rotation) throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        client.setRotateRefreshToken(rotation);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        String original = grantRecord("original", "2026-09-01T12:00:00");
        when(oauthTokenStore.readRefreshToken("refresh-1")).thenReturn(original);
        List<String> issued = new ArrayList<>();
        if (rotation == 1) {
            when(oauthTokenStore.rotateRefresh(any())).thenAnswer(call -> {
                OAuthTokenStore.RotateRefreshRequest request = call.getArgument(0);
                issued.add(request.newAccessJson());
                issued.add(request.newRefreshJson());
                return OAuthTokenStore.ROTATE_SUCCESS;
            });
        } else {
            when(oauthTokenStore.issueAccessFromRefresh(any())).thenAnswer(call -> {
                OAuthTokenStore.RefreshAccessRequest request = call.getArgument(0);
                issued.add(request.newAccessJson());
                return true;
            });
        }
        service.refreshToken("client-1", null, "refresh-1");
        assertEquals(1 + rotation, issued.size());
        for (String json : issued) {
            assertEquals("original", objectMapper.readTree(json).get("grantId").asText());
            assertEquals("2026-09-01T12:00:00", objectMapper.readTree(json).get("grantedAt").asText());
        }
    }

    /** 构造扁平授权记录测试数据 */
    private RefreshGrantVO grant(String clientId, String clientName, String scope, long expiresInSeconds) {
        RefreshGrantVO vo = new RefreshGrantVO();
        vo.setClientId(clientId);
        vo.setClientName(clientName);
        vo.setScope(scope);
        vo.setExpiresInSeconds(expiresInSeconds);
        return vo;
    }

    @Test
    void issuingRefreshTokenWritesGrantRecord() throws Exception {
        OAuthClient client = client("none", "authorization_code,refresh_token", null, 1);
        prepareAuthorizationCode(client, "code-1", VERIFIER);

        OAuthTokenVO token = service.exchangeToken("client-1", null, "code-1", REDIRECT_URI, VERIFIER);
        ArgumentCaptor<String> access = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> refresh = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq(RedisKeyUtil.oauthAccess(token.getAccessToken())),
                access.capture(), anyLong(), eq(TimeUnit.SECONDS));
        verify(valueOperations).set(eq(RedisKeyUtil.oauthRefresh(token.getRefreshToken())),
                refresh.capture(), anyLong(), eq(TimeUnit.SECONDS));
        for (String key : List.of("grantId", "grantedAt")) {
            var field = objectMapper.readTree(access.getValue()).get(key);
            assertNotNull(field);
            assertEquals(field, objectMapper.readTree(refresh.getValue()).get(key));
        }

        // 签发 refresh_token 时必须同步写入授权台账，且只存摘要不落明文
        ArgumentCaptor<OAuthGrant> captor = ArgumentCaptor.forClass(OAuthGrant.class);
        verify(oauthGrantMapper).insert(captor.capture());
        OAuthGrant grant = captor.getValue();
        assertEquals(9L, grant.getUid());
        assertEquals("client-1", grant.getClientId());
        assertEquals("user.read", grant.getScope());
        assertEquals(64, grant.getTokenHash().length());
        assertEquals(0, grant.getRevoked());
        assertNotNull(grant.getIssueTime());
        assertNotNull(grant.getExpireTime());
    }

    @Test
    void confidentialClientWithAllScopeCanRequestAnySubset() {
        // 管理员手工写库授予 all 后，机密客户端可申请任意具体范围
        OAuthClient client = client("client_secret_post", "authorization_code", "secret", 0);
        client.setScopes("all");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);

        String code = service.createAuthorizationCode(
                "client-1", REDIRECT_URI, "gama-data.write", null, null, 9L);

        assertNotNull(code);
    }

    @Test
    void allScopeIsRejectedForPublicClient() {
        // 公共客户端即使被手工写库授予 all 也必须拒绝，避免 redirect_uri 被劫持后拿到全权限
        OAuthClient client = client("none", "authorization_code", null, 1);
        client.setScopes("all");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);

        BusinessException exception = assertThrows(BusinessException.class, () -> service.createAuthorizationCode(
                "client-1", REDIRECT_URI, null, OAuthUtil.pkceS256(VERIFIER), "S256", 9L));

        assertEquals(ResultCode.OAUTH_SCOPE_INVALID.getCode(), exception.getCode());
    }

    @Test
    void revokeClientAuthorizationDeletesOnlyMatchingClientTokens() throws Exception {
        Long uid = 9L;
        String indexKey = RedisKeyUtil.uidOauth(uid);
        when(setOperations.members(indexKey)).thenReturn(Set.of(
                "access:access-a", "access:access-b", "refresh:refresh-a", "refresh:dead"));
        when(valueOperations.get(RedisKeyUtil.oauthAccess("access-a")))
                .thenReturn(accessTokenJson("client-a"));
        when(valueOperations.get(RedisKeyUtil.oauthAccess("access-b")))
                .thenReturn(accessTokenJson("client-b"));
        when(valueOperations.get(RedisKeyUtil.oauthRefresh("refresh-a")))
                .thenReturn(refreshTokenJson("client-a"));
        when(valueOperations.get(RedisKeyUtil.oauthRefresh("dead"))).thenReturn(null);

        service.revokeClientAuthorization(uid, "client-a");

        // 台账按 uid+clientId 置为已吊销
        verify(oauthGrantMapper).markRevokedByUidAndClient(uid, "client-a");
        // 只删除属于 client-a 的令牌，其他 client 的令牌不受影响
        verify(redisTemplate).delete(RedisKeyUtil.oauthAccess("access-a"));
        verify(redisTemplate).delete(RedisKeyUtil.oauthRefresh("refresh-a"));
        verify(redisTemplate, never()).delete(RedisKeyUtil.oauthAccess("access-b"));
        // 匹配令牌删除索引成员；过期残留一并摘除
        verify(setOperations).remove(indexKey, "access:access-a");
        verify(setOperations).remove(indexKey, "refresh:refresh-a");
        verify(setOperations).remove(indexKey, "refresh:dead");
        verify(setOperations, never()).remove(indexKey, "access:access-b");
    }

    @Test
    void directLoginStillIssuesRefreshWithoutRefreshGrant() {
        OAuthClient client = client("client_secret_post", "authorization_code", "secret", 0);
        client.setDirectAuthEnabled(1);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);

        OAuthTokenVO result = service.issueDirectToken("client-1", 9L);

        assertNotNull(result.getRefreshToken());
        assertEquals("user.read", result.getScope());
        verify(setOperations).add(RedisKeyUtil.uidOauth(9L), "refresh:" + result.getRefreshToken());
        verify(oauthGrantMapper).insert(any(OAuthGrant.class));
    }

    @Test
    void grantingScopesPreservesFamilyAndTtlWithoutChangingOtherClients() throws Exception {
        String index = RedisKeyUtil.uidOauth(9L);
        String key = RedisKeyUtil.oauthRefresh("one");
        when(oauthClientMapper.selectById("client-1")).thenReturn(client("none", "authorization_code", null, 1));
        when(setOperations.members(index)).thenReturn(Set.of("refresh:one", "access:other", "access:dead", "unknown"));
        when(valueOperations.get(key)).thenReturn(refreshTokenJson("client-1", "family"));
        when(valueOperations.get(RedisKeyUtil.oauthAccess("other"))).thenReturn(accessTokenJson("client-2"));
        when(valueOperations.get(RedisKeyUtil.oauthAccess("dead"))).thenReturn(null);
        when(redisTemplate.getExpire(key, TimeUnit.SECONDS)).thenReturn(73L);

        service.grantUserScopes(9L, "client-1", List.of("gama-data.write", "user.read"));

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq(key), json.capture(), eq(73L), eq(TimeUnit.SECONDS));
        assertEquals("family", objectMapper.readTree(json.getValue()).path("familyId").asText());
        assertEquals("user.read,gama-data.write", objectMapper.readTree(json.getValue()).path("scope").asText());
        verify(setOperations).remove(index, "access:dead");
        verify(valueOperations, never()).set(eq(RedisKeyUtil.oauthAccess("other")), anyString(), anyLong(), any());
        verify(oauthGrantMapper).updateScopeByUidAndClient(9L, "client-1", "user.read,gama-data.write");
    }

    @Test
    void deletedUserCannotRefreshRemainingToken() throws Exception {
        when(userInfoMapper.selectById(9L)).thenReturn(null);
        when(oauthClientMapper.selectById("client-1"))
                .thenReturn(client("none", "refresh_token", null, 0));
        when(oauthTokenStore.readRefreshToken("stale")).thenReturn(refreshTokenJson("client-1"));
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.refreshToken("client-1", null, "stale"));
        assertEquals(ResultCode.OAUTH_TOKEN_INVALID.getCode(), error.getCode());
        verify(oauthTokenStore, never()).issueAccessFromRefresh(any());
        verify(oauthTokenStore, never()).rotateRefresh(any());
    }

    @Test
    void deletedUserCannotResolveRefreshOrExchangeOldAuthorizationCode() throws Exception {
        when(userInfoMapper.selectById(9L)).thenReturn(null);
        when(oauthTokenStore.readRefreshToken("stale")).thenReturn(refreshTokenJson("client-1"));
        assertThrows(BusinessException.class, () -> service.resolveRefreshToken("stale"));
        prepareAuthorizationCode(client("none", "authorization_code", null, 1), "old-code", VERIFIER);
        assertThrows(BusinessException.class,
                () -> service.exchangeToken("client-1", null, "old-code", REDIRECT_URI, VERIFIER));
        verify(valueOperations, never()).set(anyString(), anyString(), anyLong(), any());
    }

    private void prepareAuthorizationCode(OAuthClient client, String code, String verifier) throws Exception {
        String json = authorizationCodeJson(verifier);
        when(oauthClientMapper.selectById("client-1")).thenReturn(client);
        when(oauthTokenStore.readAuthorizationCode(code)).thenReturn(json);
        // 失败路径会在原子消费前退出；将成功路径专用桩标为 lenient，严格验证由各测试
        // 对 consumeAuthorizationCode 的 verify/never() 断言承担。
        lenient().when(oauthTokenStore.consumeAuthorizationCode(code, json, 300L)).thenReturn(true);
    }

    private String authorizationCodeJson(String verifier) throws JsonProcessingException {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("clientId", "client-1");
        record.put("uid", 9L);
        record.put("scope", "user.read");
        record.put("redirectUri", REDIRECT_URI);
        record.put("codeChallenge", verifier == null ? "" : OAuthUtil.pkceS256(verifier));
        return objectMapper.writeValueAsString(record);
    }

    private String refreshTokenJson(String clientId) throws JsonProcessingException {
        return refreshTokenJson(clientId, null);
    }

    /** 构造 refresh 记录；familyId 非空时模拟开启轮转后仍可继承的家族标识 */
    private String refreshTokenJson(String clientId, String familyId) throws JsonProcessingException {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("uid", 9L);
        record.put("clientId", clientId);
        record.put("scope", "user.read");
        if (familyId != null) {
            record.put("familyId", familyId);
        }
        return objectMapper.writeValueAsString(record);
    }

    private String accessTokenJson(String clientId) throws JsonProcessingException {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("uid", 9L);
        record.put("clientId", clientId);
        record.put("scope", "user.read");
        return objectMapper.writeValueAsString(record);
    }

    private OAuthClient client(String authMethod, String grantTypes, String secret, int requirePkce) {
        OAuthClient client = new OAuthClient();
        client.setId("client-1");
        client.setAuthMethods(authMethod);
        client.setGrantTypes(grantTypes);
        client.setClientSecret(secret);
        client.setRedirectUris(REDIRECT_URI);
        client.setScopes("user.read");
        client.setRequirePkce(requirePkce);
        client.setOwnerEnabled(1);
        client.setAdminApproved(1);
        return client;
    }
}
