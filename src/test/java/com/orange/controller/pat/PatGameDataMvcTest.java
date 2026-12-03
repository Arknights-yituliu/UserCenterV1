package com.orange.controller.pat;

import com.orange.common.context.OAuthTokenResolver;
import com.orange.common.exception.AkAccountExceptionHandler;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.common.util.PatUtil;
import com.orange.interceptor.OAuthAuthInterceptor;
import com.orange.interceptor.PatAuthInterceptor;
import com.orange.interceptor.UserAuthInterceptor;
import com.orange.interceptor.WebConfig;
import com.orange.service.AkAccountService;
import com.orange.service.AkOperatorStateCustomService;
import com.orange.service.EfPlayerDataService;
import com.orange.service.PatPrincipal;
import com.orange.service.PatService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PatGameDataMvcTest {

    private static final long UID = 7001L;
    private static final String PAT = PatUtil.generate();
    private static final String AK = "/pat/ak-accounts";

    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;
    private PatService patService;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(TestConfig.class, WebConfig.class, PatAuthInterceptor.class, OAuthAuthInterceptor.class,
                PatAkAccountController.class, PatEfPlayerDataController.class,
                AkAccountExceptionHandler.class, GlobalExceptionHandler.class);
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        patService = context.getBean(PatService.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("newRoutes")
    void newRoutesRequirePatAndMatchingScope(String route, MockHttpServletRequestBuilder request, String scope)
            throws Exception {
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(80001));

        request.header("Authorization", "Bearer " + PAT).param("uid", "9999");
        authorize("config.read");
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(80008));
        verifyNoInteractions(context.getBean(AkAccountService.class),
                context.getBean(AkOperatorStateCustomService.class), context.getBean(EfPlayerDataService.class));

        authorize(scope);
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        verifyNoInteractions(context.getBean(OAuthTokenResolver.class));
    }

    static Stream<Arguments> newRoutes() {
        return Stream.of(
                Arguments.of("列出明日方舟账号", get(AK), "arknights-data.read"),
                Arguments.of("列出终末地角色", get("/pat/ef-accounts"), "endfield-data.read"));
    }

    @Test
    void arknightsPatDoesNotExposeRemovedRoutes() {
        var mappings = context.getBean(RequestMappingHandlerMapping.class).getHandlerMethods().keySet();
        var routes = mappings.stream().flatMap(mapping -> mapping.getPatternValues().stream()
                .filter(path -> path.startsWith(AK))
                .flatMap(path -> mapping.getMethodsCondition().getMethods().stream()
                        .map(method -> method + " " + path)))
                .toList();
        assertThat(routes).doesNotContain("GET " + AK + "/items", "DELETE " + AK, "POST " + AK + "/default/update",
                "POST " + AK + "/profiles", "DELETE " + AK + "/profiles");
    }

    private void authorize(String scope) {
        when(patService.resolve(PAT)).thenReturn(new PatPrincipal(UID, "pat-app", scope, null, true));
    }

    @Configuration
    @EnableWebMvc
    static class TestConfig {
        @Bean PatService patService() { return mock(PatService.class); }
        @Bean OAuthTokenResolver oauthTokenResolver() { return mock(OAuthTokenResolver.class); }
        @Bean UserAuthInterceptor userAuthInterceptor() { return mock(UserAuthInterceptor.class); }
        @Bean AkAccountService akAccountService() { return mock(AkAccountService.class); }
        @Bean AkOperatorStateCustomService customOperatorService() { return mock(AkOperatorStateCustomService.class); }
        @Bean EfPlayerDataService efPlayerDataService() { return mock(EfPlayerDataService.class); }
    }
}
