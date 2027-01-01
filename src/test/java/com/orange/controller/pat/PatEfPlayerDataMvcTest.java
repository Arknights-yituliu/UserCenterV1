package com.orange.controller.pat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.orange.common.context.PatContext;
import com.orange.common.context.UserContext;
import com.orange.common.exception.BusinessException;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.common.util.PatUtil;
import com.orange.entity.dto.pat.PatPayload;
import com.orange.entity.po.EfPlayerData;
import com.orange.interceptor.OAuthAuthInterceptor;
import com.orange.interceptor.PatAuthInterceptor;
import com.orange.interceptor.UserAuthInterceptor;
import com.orange.interceptor.WebConfig;
import com.orange.mapper.ef.EfAccountBindingMapper;
import com.orange.mapper.ef.EfPlayerDataMapper;
import com.orange.mapper.ef.EfProfileDeletionMapper;
import com.orange.service.EfPlayerDataService;
import com.orange.service.PatPrincipal;
import com.orange.service.PatService;
import com.orange.service.impl.EfPlayerDataServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 使用生产 WebConfig、PAT 拦截器与真实读写服务，仅模拟数据库、Redis 与令牌查询。 */
class PatEfPlayerDataMvcTest {

    private static final String PATH = "/pat/ef-accounts/player-data";
    private static final long UID = 7001L;
    private static final String PAT = PatUtil.generate();
    private static final String LEGACY_PAT = "0123456789abcdef".repeat(4);
    private static final String SAVE_BODY = """
            {"roleId":"other-role","serverId":"2","serverType":"official","serverName":"官服",
             "nickName":"山桜","playerData":{"base":{"level":60},"chars":[{"id":"char-1"}]}}
            """;

    private AnnotationConfigWebApplicationContext context;
    private MockMvc mockMvc;
    private PatService patService;
    private EfAccountBindingMapper bindingMapper;
    private EfPlayerDataMapper playerDataMapper;
    private StringRedisTemplate stringRedisTemplate;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(TestWebConfig.class, WebConfig.class);
        context.refresh();
        patService = context.getBean(PatService.class);
        bindingMapper = context.getBean(EfAccountBindingMapper.class);
        playerDataMapper = context.getBean(EfPlayerDataMapper.class);
        stringRedisTemplate = context.getBean(StringRedisTemplate.class);
        // 排除 Spring 初始化回调，仅检查请求处理期间是否访问限流设施。
        clearInvocations(stringRedisTemplate);
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void tearDown() {
        assertThat(UserContext.getUid()).isNull();
        assertThatThrownBy(PatContext::require).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 80001);
        context.close();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"not-a-pat", "ordinary-access-token"})
    void rejectsMissingOrMalformedCredentials(String token) throws Exception {
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + (token == null ? "" : token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(80001));
        verifyNoInteractions(patService, bindingMapper, playerDataMapper);
    }

    @Test
    void rejectsMissingHeaderAndUnknownOrExpiredPat() throws Exception {
        mockMvc.perform(get(PATH))
                .andExpect(jsonPath("$.code").value(80001));
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + PAT))
                .andExpect(jsonPath("$.code").value(80001));
        verifyNoInteractions(bindingMapper, playerDataMapper);
    }

    @ParameterizedTest
    @ValueSource(strings = {"gama-data.read", "all"})
    void readsPayloadRoleAndServerWithSupportedScopes(String scope) throws Exception {
        authorize(scope, payload(" role-1 ", " 1 "));
        boundData("role-1", "1");

        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + PAT)
                        .param("uid", "9999"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-cache"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.roleId").value("role-1"))
                .andExpect(jsonPath("$.data.serverId").value("1"))
                .andExpect(jsonPath("$.data.playerData.base.level").value(60))
                .andExpect(jsonPath("$.data.updateTime").value("2026-11-19T12:00:00"));

        verify(bindingMapper).countBinding("role-1", "1", UID);
        verify(playerDataMapper).selectByRoleAndServer("role-1", "1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"arknights-data.read", "gama-data.write", "config.read", ""})
    void rejectsMissingReadScopeBeforeReadingData(String scope) throws Exception {
        authorize(scope, payload("role-1", "1"));
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + PAT))
                .andExpect(jsonPath("$.code").value(80008));
        verifyNoInteractions(bindingMapper, playerDataMapper);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void missingGameUidNeverFallsBackToAnotherRole(String gameUid) throws Exception {
        authorize("gama-data.read", payload(gameUid, "1"));
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + PAT))
                .andExpect(jsonPath("$.code").value(90020));
        verifyNoInteractions(bindingMapper, playerDataMapper);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void explicitTargetCannotOverridePayloadForEitherTokenGeneration(boolean prefixed) throws Exception {
        String token = prefixed ? PAT : LEGACY_PAT;
        when(patService.resolve(token)).thenReturn(new PatPrincipal(UID, "this_land_cloud",
                "gama-data.read", payload("role-1", "1"), prefixed, () -> true));
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + token)
                        .param("roleId", "other-role").param("serverId", "2").param("uid", "9999"))
                .andExpect(jsonPath("$.code").value(90020));
        verifyNoInteractions(bindingMapper, playerDataMapper);
    }

    @Test
    void incompleteTargetDoesNotFallBackToPayload() throws Exception {
        authorize("gama-data.read", payload("role-1", "1"));
        for (var request : List.of(get(PATH).param("roleId", "other-role"), get(PATH).param("serverId", "1"),
                get(PATH).param("roleId", " ").param("serverId", "1"),
                get(PATH).param("roleId", "role-1").param("serverId", ""))) {
            mockMvc.perform(request.header("TCL-Token", PAT)).andExpect(jsonPath("$.code").value(90020));
        }
        verifyNoInteractions(bindingMapper, playerDataMapper);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void missingServerNeverGrantsAccess(String serverId) throws Exception {
        authorize("gama-data.read", payload("role-1", serverId));
        mockMvc.perform(get(PATH).header("TCL-Token", PAT)).andExpect(jsonPath("$.code").value(90020));
        verifyNoInteractions(bindingMapper, playerDataMapper);
    }

    @Test
    void unboundRoleOrServerCannotReadData() throws Exception {
        authorize("gama-data.read", payload("role-1", "2"));
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + PAT))
                .andExpect(jsonPath("$.code").value(90020));
        verify(bindingMapper).lockBindingId("role-1", "2", UID);
        verifyNoInteractions(playerDataMapper);
    }

    @Test
    void invalidRoleOrServerIsRejectedBeforeQuerying() throws Exception {
        authorize("gama-data.read", payload("role with spaces", "1"));
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + PAT))
                .andExpect(jsonPath("$.code").value(10002));
        authorize("gama-data.read", payload("role-1", "x".repeat(17)));
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + PAT))
                .andExpect(jsonPath("$.code").value(10002));
        verifyNoInteractions(bindingMapper, playerDataMapper);
    }

    @Test
    void boundRoleWithoutDataReturnsSuccessfulNull() throws Exception {
        authorize("gama-data.read", payload("role-1", "1"));
        when(bindingMapper.lockBindingId("role-1", "1", UID)).thenReturn(1L);
        when(bindingMapper.countBinding("role-1", "1", UID)).thenReturn(1);
        mockMvc.perform(get(PATH).header("Authorization", "Bearer " + PAT))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isEmpty())
                .andExpect(header().string("Cache-Control", "private, no-cache"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void noPayloadReadsOnlyLatestOwnedData(boolean prefixed) throws Exception {
        String token = prefixed ? PAT : LEGACY_PAT;
        when(patService.resolve(token)).thenReturn(new PatPrincipal(UID, "this_land_cloud",
                "gama-data.read", null, prefixed, () -> true));
        var latest = new com.orange.entity.po.EfAccountBinding();
        latest.setId(123L);
        latest.setRoleId("role-1");
        latest.setServerId("2");
        when(bindingMapper.selectLatestPatBinding(UID)).thenReturn(latest);
        boundData("role-1", "2");
        mockMvc.perform(get(PATH).header("UC-Token", token).param("uid", "9999"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.serverId").value("2"));
        mockMvc.perform(get(PATH).header("UC-Token", token).param("roleId", "role-1").param("serverId", "2"))
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(get(PATH).header("UC-Token", token).param("roleId", "role-1").param("serverId", "1"))
                .andExpect(jsonPath("$.code").value(90020));
        mockMvc.perform(get(PATH).header("UC-Token", token).param("roleId", "role-1"))
                .andExpect(jsonPath("$.code").value(90020));
        verify(playerDataMapper, never()).selectLatestByOwner(any());
        verify(playerDataMapper, never()).selectByRoleAndServer("role-1", "1");
        when(bindingMapper.lockBindingId("role-1", "2", UID)).thenReturn(124L);
        mockMvc.perform(get(PATH).header("UC-Token", token)).andExpect(jsonPath("$.code").value(90020));
    }

    @Test
    void rejectsArknightsTargetWhenReadingEndfield() throws Exception {
        PatPayload other = payload("wrong-role", "1");
        other.setGameCode("Arknights");
        other.setSource("skland");
        authorize("gama-data.read", other);
        mockMvc.perform(get(PATH).header("UC-Token", PAT)).andExpect(jsonPath("$.code").value(90020));
        verifyNoInteractions(bindingMapper, playerDataMapper);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"ordinary-access-token", "not-a-pat"})
    void uploadRejectsMissingOrMalformedCredentials(String token) throws Exception {
        mockMvc.perform(post(PATH + "/save").header("Authorization", "Bearer " + (token == null ? "" : token))
                        .contentType(MediaType.APPLICATION_JSON).content(SAVE_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(80001));
        verifyNoInteractions(patService, bindingMapper, playerDataMapper, stringRedisTemplate);
    }

    @Test
    void uploadRejectsUnknownOrExpiredPat() throws Exception {
        mockMvc.perform(post(PATH + "/save").header("Authorization", "Bearer " + PAT)
                        .contentType(MediaType.APPLICATION_JSON).content(SAVE_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(80001));
        verifyNoInteractions(bindingMapper, playerDataMapper, stringRedisTemplate);
    }

    @ParameterizedTest
    @ValueSource(strings = {"gama-data.write", "all"})
    void uploadAcceptsWriteScopesForAuthorizedBinding(String scope) throws Exception {
        authorize(scope, payload("other-role", "2"));
        when(bindingMapper.lockBindingId("other-role", "2", UID)).thenReturn(1L);
        allowUpload();
        mockMvc.perform(post(PATH + "/save").header("Authorization", "Bearer " + PAT)
                        .contentType(MediaType.APPLICATION_JSON).content(SAVE_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.roleId").value("other-role"))
                .andExpect(jsonPath("$.data.serverId").value("2"))
                .andExpect(jsonPath("$.data.updateTime").isString());
        verify(bindingMapper).upsertBinding("other-role", "2", UID, "official", "官服", "山桜");
        verify(bindingMapper, never()).countBinding(anyString(), anyString(), any());
        verify(playerDataMapper).upsertPlayerData(eq("other-role"), eq("2"),
                eq("{\"base\":{\"level\":60},\"chars\":[{\"id\":\"char-1\"}]}"), any(LocalDateTime.class));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"endfield-data.read", "gama-data.read", "arknights-data.write"})
    void uploadRejectsScopesWithoutGameWrite(String scope) throws Exception {
        authorize(scope, null);
        mockMvc.perform(post(PATH + "/save").header("Authorization", "Bearer " + PAT)
                        .contentType(MediaType.APPLICATION_JSON).content(SAVE_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(80008));
        verifyNoInteractions(bindingMapper, playerDataMapper, stringRedisTemplate);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void uploadRejectsCrossTargetForBothTokenGenerations(boolean prefixed) throws Exception {
        String token = prefixed ? PAT : LEGACY_PAT;
        when(patService.resolve(token)).thenReturn(new PatPrincipal(UID, "this_land_cloud",
                "gama-data.write", payload("pat-read-role", "1"), prefixed, () -> true));
        mockMvc.perform(post(PATH + "/save").header("TCL-Token", token)
                        .contentType(MediaType.APPLICATION_JSON).content(SAVE_BODY))
                .andExpect(jsonPath("$.code").value(90020));
        verifyNoInteractions(bindingMapper, playerDataMapper, stringRedisTemplate);
    }

    @Test
    void uploadCannotInferMissingServerFromPayloadOrSnapshot() throws Exception {
        authorize("gama-data.write", payload("role-1", "1"));
        mockMvc.perform(post(PATH + "/save").header("Authorization", "Bearer " + PAT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roleId\":\"role-1\",\"playerData\":{\"base\":{\"serverId\":\"1\"}}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.msg").value("serverId不能为空"));
        verifyNoInteractions(bindingMapper, playerDataMapper, stringRedisTemplate);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"roleId\":\"role-1\",\"serverId\":\"1\"}",
            "{\"roleId\":\"   \",\"serverId\":\"1\",\"playerData\":{}}"})
    void uploadValidatesRequiredFields(String body) throws Exception {
        authorize("gama-data.write", null);
        mockMvc.perform(post(PATH + "/save").header("Authorization", "Bearer " + PAT)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10002));
        verifyNoInteractions(bindingMapper, playerDataMapper, stringRedisTemplate);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"roleId\":\"role with spaces\",\"serverId\":\"1\",\"playerData\":{}}",
            "{\"roleId\":\"role-1\",\"serverId\":\"非ASCII\",\"playerData\":{}}",
            "{\"roleId\":\"role-1\",\"serverId\":\"1\",\"playerData\":[]}",
            "{\"roleId\":\"role-1\",\"serverId\":\"1\",\"playerData\":\"text\"}"})
    void uploadRejectsInvalidIdentityOrNonObjectDataBeforeRateLimiting(String body) throws Exception {
        var json = new ObjectMapper().readTree(body);
        authorize("gama-data.write", payload(json.get("roleId").asText(), json.get("serverId").asText()));
        mockMvc.perform(post(PATH + "/save").header("Authorization", "Bearer " + PAT)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10002));
        verifyNoInteractions(bindingMapper, playerDataMapper, stringRedisTemplate);
    }

    @Test
    void uploadPreservesRoleRateLimitAndDoesNotWriteWhenQuotaIsUsed() throws Exception {
        authorize("gama-data.write", payload("other-role", "2"));
        when(bindingMapper.lockBindingId("other-role", "2", UID)).thenReturn(1L);
        ValueOperations<String, String> operations = allowUpload();
        when(operations.setIfAbsent(anyString(), eq("1"), eq(Duration.ofSeconds(2)))).thenReturn(false);
        mockMvc.perform(post(PATH + "/save").header("Authorization", "Bearer " + PAT)
                        .contentType(MediaType.APPLICATION_JSON).content(SAVE_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(30006));
        verifyNoInteractions(playerDataMapper);
    }

    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> allowUpload() {
        ValueOperations<String, String> operations = mock(ValueOperations.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(operations);
        when(operations.setIfAbsent(anyString(), eq("1"), eq(Duration.ofSeconds(2)))).thenReturn(true);
        return operations;
    }

    @Test
    void singleProfileChecksServerRoleAndCurrentBindingBeforeReadingOrSaving() throws Exception {
        var target = payload("other-role", "2");
        target.setGameCode("Arknights:Endfield");
        authorize("gama-data.read,gama-data.write", target);
        mockMvc.perform(get(PATH).header("TCL-Token", PAT).param("roleId", "other-role").param("serverId", "1"))
                .andExpect(jsonPath("$.code").value(90020));
        for (var body : new String[]{SAVE_BODY.replace("other-role", "another"), SAVE_BODY.replace("2", "1")}) {
            mockMvc.perform(post(PATH + "/save").header("TCL-Token", PAT)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(jsonPath("$.code").value(90020));
        }
        verifyNoInteractions(bindingMapper, playerDataMapper, stringRedisTemplate);
        when(bindingMapper.lockBindingId("other-role", "2", UID)).thenReturn(null, null, 123L);
        mockMvc.perform(get(PATH).header("TCL-Token", PAT)).andExpect(jsonPath("$.code").value(90020));
        mockMvc.perform(post(PATH + "/save").header("TCL-Token", PAT)
                .contentType(MediaType.APPLICATION_JSON).content(SAVE_BODY)).andExpect(jsonPath("$.code").value(90020));
        verifyNoInteractions(playerDataMapper, stringRedisTemplate);
        boundData("other-role", "2");
        allowUpload();
        mockMvc.perform(get(PATH).header("TCL-Token", PAT)).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.roleId").value("other-role"));
        mockMvc.perform(post(PATH + "/save").header("TCL-Token", PAT)
                .contentType(MediaType.APPLICATION_JSON).content(SAVE_BODY)).andExpect(jsonPath("$.code").value(200));
    }

    private void authorize(String scope, PatPayload payload) {
        when(patService.resolve(PAT)).thenReturn(new PatPrincipal(UID, "this_land_cloud", scope, payload, true, () -> true));
    }

    private PatPayload payload(String roleId, String serverId) {
        PatPayload payload = new PatPayload();
        payload.setGameCode("Arknights:Endfield");
        payload.setGameUid(roleId);
        payload.setServerId(serverId);
        return payload;
    }

    private void boundData(String roleId, String serverId) {
        when(bindingMapper.lockBindingId(roleId, serverId, UID)).thenReturn(123L);
        when(bindingMapper.countBinding(roleId, serverId, UID)).thenReturn(1);
        when(playerDataMapper.selectByRoleAndServer(roleId, serverId)).thenReturn(data(roleId, serverId));
    }

    private EfPlayerData data(String roleId, String serverId) {
        EfPlayerData data = new EfPlayerData();
        data.setRoleId(roleId);
        data.setServerId(serverId);
        data.setPlayerData("{\"base\":{\"level\":60}}");
        data.setUpdateTime(LocalDateTime.of(2026, 11, 19, 12, 0));
        return data;
    }

    @Configuration
    @EnableWebMvc
    static class TestWebConfig implements WebMvcConfigurer {

        @Override
        public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
            converters.stream().filter(MappingJackson2HttpMessageConverter.class::isInstance)
                    .map(MappingJackson2HttpMessageConverter.class::cast)
                    .forEach(converter -> converter.getObjectMapper()
                            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS));
        }

        @Bean
        PatService patService() { return mock(PatService.class); }

        @Bean
        EfAccountBindingMapper bindingMapper() { return mock(EfAccountBindingMapper.class); }

        @Bean
        EfPlayerDataMapper playerDataMapper() { return mock(EfPlayerDataMapper.class); }

        @Bean
        UserAuthInterceptor userAuthInterceptor() { return mock(UserAuthInterceptor.class); }

        @Bean
        OAuthAuthInterceptor oauthAuthInterceptor() { return mock(OAuthAuthInterceptor.class); }

        @Bean
        PatAuthInterceptor patAuthInterceptor(PatService patService) { return new PatAuthInterceptor(patService); }

        @Bean
        StringRedisTemplate stringRedisTemplate() { return mock(StringRedisTemplate.class); }

        @Bean
        EfPlayerDataService efPlayerDataService(EfAccountBindingMapper bindings, EfPlayerDataMapper data,
                                               StringRedisTemplate redis) {
            return new EfPlayerDataServiceImpl(bindings, data, new ObjectMapper(), redis,
                    mock(EfProfileDeletionMapper.class), patService());
        }

        @Bean
        PatEfPlayerDataController controller(EfPlayerDataService service) { return new PatEfPlayerDataController(service); }

        @Bean
        GlobalExceptionHandler exceptionHandler() { return new GlobalExceptionHandler(); }
    }
}
