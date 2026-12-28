package com.orange.controller.pat;

import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.common.util.PatUtil;
import com.orange.entity.dto.pat.PatPayload;
import com.orange.entity.vo.akoperator.OperatorListVO;
import com.orange.interceptor.PatAuthInterceptor;
import com.orange.service.AkAccountService;
import com.orange.service.AkOperatorStateCustomService;
import com.orange.service.PatPrincipal;
import com.orange.service.PatService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * PAT 干员数据接口的 MVC 契约测试
 *
 * <p>最小 WebMVC 上下文，只注册拦截器、控制器与异常处理器，验证三件事：拦截器确实挂在
 * {@code /pat/**} 上、账号按参数和 payload 的优先级选择、归属校验失败按 80008 返回。
 * 不启动数据库与 Redis。</p>
 *
 * @author UserCenter
 */
class PatAkAccountMvcTest {

    private static final long UID = 7001L;

    private static final String SCOPE = "gama-data.read";

    private static final String PAT = PatUtil.generate();

    private AnnotationConfigWebApplicationContext context;

    private PatService patService;

    private AkAccountService akAccountService;
    private AkOperatorStateCustomService customOperatorService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(TestWebConfig.class);
        context.refresh();
        patService = context.getBean(PatService.class);
        akAccountService = context.getBean(AkAccountService.class);
        customOperatorService = context.getBean(AkOperatorStateCustomService.class);
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void missingPatIsRejectedWith80001() throws Exception {
        mockMvc.perform(get("/pat/ak-accounts/operators"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ResultCode.NOT_LOGIN.getCode()))
                .andExpect(jsonPath("$.msg").value("缺少 PAT"));
    }

    @Test
    void malformedPatIsRejectedWithoutQuerying() throws Exception {
        mockMvc.perform(get("/pat/ak-accounts/operators")
                        .header("Authorization", "Bearer not-a-pat"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ResultCode.NOT_LOGIN.getCode()));
    }

    @Test
    void validPatReadsAccountFromPayload() throws Exception {
        PatPayload gamePayload = payload("123456789", "skland");
        when(patService.resolve(PAT)).thenReturn(principal(SCOPE, gamePayload));
        when(akAccountService.listOperators(UID, "123456789", "skland"))
                .thenReturn(new OperatorListVO("123456789", List.of()));

        mockMvc.perform(get("/pat/ak-accounts/operators")
                        .header("Authorization", "Bearer " + PAT))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-cache"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.akUid").value("123456789"))
                .andExpect(jsonPath("$.data.items").isEmpty());

        verify(customOperatorService, never()).listCustomOperators(any(), any(), any());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"custom", "manual", "third_party", "script", "SKLAND", " skland "})
    void nonSklandPayloadReadsItsBoundProfile(String source) throws Exception {
        String subaccountUid = UID + "_1";
        PatPayload payload = payload(subaccountUid, source);
        when(patService.resolve(PAT)).thenReturn(principal("gama-data.read", payload));
        when(customOperatorService.listCustomOperators(UID, subaccountUid, null)).thenReturn(List.of());

        mockMvc.perform(get("/pat/ak-accounts/operators")
                        .header("Authorization", "Bearer " + PAT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.akUid").value(subaccountUid));

        verify(customOperatorService).listCustomOperators(UID, subaccountUid, null);
        verify(akAccountService, never()).listOperators(any(), any(), any());
    }

    @Test
    void payloadWithoutGameUidIsRejectedWith10002() throws Exception {
        when(patService.resolve(PAT)).thenReturn(principal(SCOPE, new PatPayload()));

        mockMvc.perform(get("/pat/ak-accounts/operators")
                        .header("Authorization", "Bearer " + PAT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ResultCode.PARAM_VALID_ERROR.getCode()))
                .andExpect(jsonPath("$.msg").value("PAT 未配置 game_uid"));
    }

    @Test
    void blankGameUidIsRejectedInsteadOfFallingBackToDefaultSource() throws Exception {
        when(patService.resolve(PAT)).thenReturn(principal(SCOPE, payload("   ")));

        mockMvc.perform(get("/pat/ak-accounts/operators")
                        .header("Authorization", "Bearer " + PAT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ResultCode.PARAM_VALID_ERROR.getCode()));

        verify(akAccountService, never()).listOperators(any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({"999,skland", "7001_2,third_party"})
    void explicitTargetOverridesPayloadAndUsesPatIdentity(String akUid, String source) throws Exception {
        when(patService.resolve(PAT)).thenReturn(principal(SCOPE, payload("123456789", "skland")));
        when(akAccountService.listOperators(UID, akUid, source)).thenReturn(new OperatorListVO(akUid, List.of()));

        mockMvc.perform(get("/pat/ak-accounts/operators").param("akUid", akUid).param("source", source)
                        .param("uid", "9000").header("Authorization", "Bearer " + PAT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.akUid").value(akUid));

        verify(akAccountService).listOperators(UID, akUid, source);
        verifyNoMoreInteractions(akAccountService);
        verifyNoInteractions(customOperatorService);
    }

    @ParameterizedTest
    @CsvSource({"999,", ",skland", "999,''", "'   ',skland", "'',''"})
    void incompleteExplicitTargetIsRejectedWithoutFallback(String akUid, String source) throws Exception {
        when(patService.resolve(PAT)).thenReturn(principal(SCOPE, payload("123456789", "skland")));
        MockHttpServletRequestBuilder request = get("/pat/ak-accounts/operators")
                .header("Authorization", "Bearer " + PAT);
        if (akUid != null) {
            request.param("akUid", akUid);
        }
        if (source != null) {
            request.param("source", source);
        }

        mockMvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ResultCode.PARAM_VALID_ERROR.getCode()));
        verifyNoInteractions(akAccountService, customOperatorService);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void missingPayloadFallsBackToDefaultSource(boolean prefixed) throws Exception {
        String token = prefixed ? PAT : "0123456789abcdef".repeat(4);
        when(patService.resolve(token)).thenReturn(new PatPrincipal(UID, "this_land_cloud", SCOPE, null, prefixed));
        when(akAccountService.listOperators(UID, null, null))
                .thenReturn(new OperatorListVO("123456789", List.of()));

        mockMvc.perform(get("/pat/ak-accounts/operators")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-cache"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.akUid").value("123456789"));
    }

    @Test
    void ignoresEndfieldDefaultWhenReadingArknights() throws Exception {
        PatPayload other = new PatPayload();
        other.setGameCode("Arknights:Endfield");
        other.setGameUid("wrong-role");
        when(patService.resolve(PAT)).thenReturn(principal(SCOPE, other));
        when(akAccountService.listOperators(UID, null, null)).thenReturn(new OperatorListVO("default", List.of()));
        mockMvc.perform(get("/pat/ak-accounts/operators").header("Authorization", "Bearer " + PAT))
                .andExpect(jsonPath("$.data.akUid").value("default"));
    }

    @Test
    void legacyTokenWithStoredPayloadUsesThatTarget() throws Exception {
        String legacy = "0123456789abcdef".repeat(4);
        when(patService.resolve(legacy)).thenReturn(
                new PatPrincipal(UID, "this_land_cloud", SCOPE, payload("999", "skland"), false));
        when(akAccountService.listOperators(UID, "999", "skland")).thenReturn(new OperatorListVO("999", List.of()));

        mockMvc.perform(get("/pat/ak-accounts/operators")
                        .header("Authorization", "Bearer " + legacy))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.akUid").value("999"));
    }

    @Test
    void missingScopeIsRejectedWith80008() throws Exception {
        when(patService.resolve(PAT)).thenReturn(principal("config.read", payload("123456789")));

        mockMvc.perform(get("/pat/ak-accounts/operators").param("akUid", "999").param("source", "skland")
                        .header("Authorization", "Bearer " + PAT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ResultCode.FORBIDDEN.getCode()));
    }

    @Test
    void explicitUnboundAccountIsRejectedWithoutFallingBackToPayload() throws Exception {
        when(patService.resolve(PAT)).thenReturn(principal(SCOPE, payload("123456789", "skland")));
        when(akAccountService.listOperators(UID, "999", "skland"))
                .thenThrow(new BusinessException(ResultCode.FORBIDDEN));

        mockMvc.perform(get("/pat/ak-accounts/operators").param("akUid", "999").param("source", "skland")
                        .header("Authorization", "Bearer " + PAT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ResultCode.FORBIDDEN.getCode()));

        verify(akAccountService).listOperators(UID, "999", "skland");
        verifyNoMoreInteractions(akAccountService);
        verifyNoInteractions(customOperatorService);
    }

    @Test
    void accountNotOwnedIsRejectedWith80008() throws Exception {
        when(patService.resolve(PAT)).thenReturn(principal(SCOPE, payload("999", "skland")));
        when(akAccountService.listOperators(UID, "999", "skland"))
                .thenThrow(new BusinessException(ResultCode.FORBIDDEN));

        mockMvc.perform(get("/pat/ak-accounts/operators")
                        .header("Authorization", "Bearer " + PAT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ResultCode.FORBIDDEN.getCode()));
    }

    @Test
    void nonSklandPatCannotReadAnotherUsersProfile() throws Exception {
        String subaccountUid = "9000_1";
        when(patService.resolve(PAT)).thenReturn(principal(SCOPE, payload(subaccountUid, "third_party")));
        when(customOperatorService.listCustomOperators(UID, subaccountUid, null))
                .thenThrow(new BusinessException(ResultCode.FORBIDDEN));

        mockMvc.perform(get("/pat/ak-accounts/operators")
                        .header("Authorization", "Bearer " + PAT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(ResultCode.FORBIDDEN.getCode()));

        verify(akAccountService, never()).listOperators(any(), any(), any());
    }

    private PatPrincipal principal(String scope, PatPayload payload) {
        return new PatPrincipal(UID, "this_land_cloud", scope, payload, true);
    }

    private PatPayload payload(String gameUid) {
        return payload(gameUid, null);
    }

    private PatPayload payload(String gameUid, String source) {
        PatPayload payload = new PatPayload();
        payload.setGameUid(gameUid);
        payload.setSource(source);
        return payload;
    }

    @Configuration
    @EnableWebMvc
    static class TestWebConfig implements WebMvcConfigurer {

        @Bean
        PatService patService() {
            return mock(PatService.class);
        }

        @Bean
        AkAccountService akAccountService() {
            return mock(AkAccountService.class);
        }

        @Bean
        PatAuthInterceptor patAuthInterceptor(PatService patService) {
            return new PatAuthInterceptor(patService);
        }

        @Bean
        AkOperatorStateCustomService customOperatorService() {
            return mock(AkOperatorStateCustomService.class);
        }

        @Bean
        PatAkAccountController patAkAccountController(AkAccountService akAccountService,
                                                      AkOperatorStateCustomService customOperatorService) {
            return new PatAkAccountController(akAccountService, customOperatorService);
        }

        @Bean
        GlobalExceptionHandler globalExceptionHandler() {
            return new GlobalExceptionHandler();
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(patAuthInterceptor(patService())).addPathPatterns("/pat/**");
        }
    }
}
