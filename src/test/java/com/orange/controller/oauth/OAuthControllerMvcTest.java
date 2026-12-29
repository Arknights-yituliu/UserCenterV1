package com.orange.controller.oauth;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.orange.common.config.CorsConfig;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.entity.dto.oauth.LoginTicketRequest;
import com.orange.entity.vo.oauth.LoginTicketVO;
import com.orange.entity.vo.oauth.OAuthTokenVO;
import com.orange.service.OAuthClientOriginCache;
import com.orange.service.OAuthTokenService;
import com.orange.service.AccountDeletionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OAuth 表单端点与动态 CORS 白名单的 MVC 契约测试。
 *
 * <p>使用最小 WebMVC 上下文，只注册本控制器、异常处理器和 CORS 配置，避免数据库、
 * Redis 或完整应用启动影响 HTTP 参数绑定与跨域响应的验证。</p>
 */
class OAuthControllerMvcTest {

    private static final String ENABLE_ORIGIN_ALLOWLIST = "cors.origin-allowlist-enabled=true";

    private AnnotationConfigWebApplicationContext context;
    private OAuthTokenService oauthTokenService;
    private OAuthClientOriginCache originCache;

    private MockMvc createMockMvc(String... properties) {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        TestPropertyValues.of(properties).applyTo(context);
        context.register(TestWebConfig.class, CorsConfig.class);
        context.refresh();
        oauthTokenService = context.getBean(OAuthTokenService.class);
        originCache = context.getBean(OAuthClientOriginCache.class);
        when(originCache.isAllowed("https://spa.example.com")).thenReturn(true);
        when(originCache.isAllowed("http://localhost:5173")).thenReturn(true);
        return MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(CorsFilter.class))
                .build();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void loginTicketReceivesAuthorizationParametersInJson() throws Exception {
        MockMvc mvc = createMockMvc();
        var expected = new LoginTicketRequest("code", "client-1", "https://spa.example.com/callback",
                "user.read", "state-1", "challenge", "S256");
        LoginTicketVO ticket = new LoginTicketVO();
        ticket.setTicket("one-time");
        when(oauthTokenService.createLoginTicket(eq(expected), any())).thenReturn(ticket);
        mvc.perform(post("/oauth2/ticket").contentType(MediaType.APPLICATION_JSON).content("""
                        {"response_type":"code","client_id":"client-1","redirect_uri":"https://spa.example.com/callback",
                         "scope":"user.read","state":"state-1","code_challenge":"challenge","code_challenge_method":"S256"}
                        """))
                .andExpect(jsonPath("$.data.ticket").value("one-time"))
                .andExpect(jsonPath("$.requestId").doesNotHaveJsonPath());
        verify(oauthTokenService).createLoginTicket(eq(expected), any());
    }

    @Test
    void loginTicketRequiresAnAuthorizationTarget() throws Exception {
        MockMvc mvc = createMockMvc();
        mvc.perform(post("/oauth2/ticket").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(jsonPath("$.code").value(ResultCode.PARAM_VALID_ERROR.getCode()));
        verifyNoInteractions(oauthTokenService);
    }

    @Test
    void ticketFormAndServerFailuresCanBeLocatedByResponseId() throws Exception {
        MockMvc mvc = createMockMvc();
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        try {
            var form = mvc.perform(post("/oauth2/ticket?state=private-query")
                            .header("Origin", "https://spa.example.com")
                            .header("Authorization", "Bearer private-header")
                            .header("X-Request-Id", "untrusted-id")
                            .contentType("application/x-www-form-urlencoded;note=private-param")
                            .content(new byte[0]))
                    .andExpect(status().isUnsupportedMediaType())
                    .andExpect(header().string("Access-Control-Expose-Headers", containsString("X-Request-Id")))
                    .andExpect(jsonPath("$.code").value(10002))
                    .andExpect(jsonPath("$.msg").value(containsString("application/json")))
                    .andReturn().getResponse();
            String id = form.getHeader("X-Request-Id");
            assertThat(id).isNotBlank().isNotEqualTo("untrusted-id");
            assertThat(form.getContentAsString()).contains("\"requestId\":\"" + id + "\"");
            assertThat(logs.list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getThrowableProxy()).isNull();
                assertThat(event.getFormattedMessage()).contains("requestId=" + id, "method=POST",
                        "path=/oauth2/ticket", "HttpMediaTypeNotSupportedException",
                        "contentType=application/x-www-form-urlencoded", "contentLength=0")
                        .doesNotContain("private-query", "private-header", "untrusted-id", "private-param");
            });
            verifyNoInteractions(oauthTokenService);

            when(oauthTokenService.createLoginTicket(any(), any()))
                    .thenThrow(new IllegalStateException("internal-only"))
                    .thenThrow(new BusinessException(ResultCode.SYSTEM_ERROR));
            for (int i = 0; i < 2; i++) {
                logs.list.clear();
                var failure = mvc.perform(post("/oauth2/ticket").contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"response_type":"code","client_id":"demo","redirect_uri":"https://example.org"}
                                        """))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.code").value(40001))
                        .andExpect(jsonPath("$.msg").value(ResultCode.SYSTEM_ERROR.getMessage()))
                        .andReturn().getResponse();
                String errorId = failure.getHeader("X-Request-Id");
                assertThat(errorId).isNotBlank().isNotEqualTo(id);
                assertThat(failure.getContentAsString()).contains(errorId).doesNotContain("internal-only");
                assertThat(logs.list).singleElement().satisfies(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                    assertThat(event.getFormattedMessage()).contains("requestId=" + errorId, "code=40001");
                    assertThat(event.getThrowableProxy()).isNotNull();
                });
            }
        } finally {
            logger.detachAppender(logs);
            logs.stop();
        }
    }

    @Test
    void wrongMethodAndMissingParameterAreRequestErrors() throws Exception {
        MockMvc mvc = createMockMvc();
        mvc.perform(get("/oauth2/ticket"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", containsString("POST")))
                .andExpect(jsonPath("$.msg").value(containsString("POST")))
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
        mvc.perform(get("/oauth2/consent/info"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.msg").value(containsString("pending_id")));
        verifyNoInteractions(oauthTokenService);
    }

    @Test
    void publicClientTokenRequestDoesNotRequireClientSecretParameter() throws Exception {
        MockMvc mockMvc = createMockMvc("cors.origin-allowlist-enabled=false");
        OAuthTokenVO response = new OAuthTokenVO();
        response.setAccessToken("access-1");
        response.setTokenType("Bearer");
        response.setExpiresIn(7200L);
        response.setRefreshToken("refresh-1");
        when(oauthTokenService.issueToken(
                eq("authorization_code"), eq("client-1"), eq(null),
                eq("code-1"), eq("https://spa.example.com/callback"), eq("verifier-1"), eq(null)))
                .thenReturn(response);

        mockMvc.perform(post("/oauth2/token")
                        .header("Origin", "https://unlisted.example.com")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "authorization_code")
                        .param("client_id", "client-1")
                        .param("code", "code-1")
                        .param("redirect_uri", "https://spa.example.com/callback")
                        .param("code_verifier", "verifier-1"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://unlisted.example.com"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.access_token").value("access-1"))
                .andExpect(jsonPath("$.data.refresh_token").value("refresh-1"));

        verify(oauthTokenService).issueToken(
                "authorization_code", "client-1", null,
                "code-1", "https://spa.example.com/callback", "verifier-1", null);
    }

    @Test
    void defaultCorsAllowsUnlistedOriginPreflight() throws Exception {
        MockMvc mockMvc = createMockMvc();
        mockMvc.perform(options("/open/ak-operator-statistics/result")
                        .header("Origin", "https://unlisted.example.com")
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "Authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://unlisted.example.com"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"))
                .andExpect(header().string("Access-Control-Allow-Headers", "Authorization"));
        verifyNoInteractions(originCache);
    }

    @Test
    void allowedOriginPreflightReturnsCorsHeaders() throws Exception {
        MockMvc mockMvc = createMockMvc(ENABLE_ORIGIN_ALLOWLIST);
        mockMvc.perform(options("/oauth2/token")
                        .header("Origin", "https://spa.example.com")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://spa.example.com"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
    }

    @Test
    void allowedOriginPreflightReturnsCorsHeadersForAnyPath() throws Exception {
        MockMvc mockMvc = createMockMvc(ENABLE_ORIGIN_ALLOWLIST);
        mockMvc.perform(options("/open/ak-operator-statistics/result")
                        .header("Origin", "https://spa.example.com")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://spa.example.com"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
    }

    @Test
    void unknownOriginPreflightDoesNotReceiveCorsPermission() throws Exception {
        MockMvc mockMvc = createMockMvc(ENABLE_ORIGIN_ALLOWLIST);
        mockMvc.perform(options("/oauth2/token")
                        .header("Origin", "https://attacker.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void businessFailureKeepsUnifiedResponseEnvelope() throws Exception {
        MockMvc mockMvc = createMockMvc();
        when(oauthTokenService.issueToken(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new BusinessException(ResultCode.OAUTH_PKCE_INVALID));

        mockMvc.perform(post("/oauth2/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "authorization_code")
                        .param("client_id", "client-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(90008))
                .andExpect(jsonPath("$.msg").value(ResultCode.OAUTH_PKCE_INVALID.getMessage()));
    }

    @Configuration
    @EnableWebMvc
    static class TestWebConfig {

        @Bean
        OAuthTokenService oauthTokenService() {
            return mock(OAuthTokenService.class);
        }

        @Bean
        OAuthClientOriginCache oauthClientOriginCache() {
            return mock(OAuthClientOriginCache.class);
        }

        @Bean
        OAuthController oauthController(OAuthTokenService oauthTokenService) {
            return new OAuthController(oauthTokenService, mock(AccountDeletionService.class));
        }

        @Bean
        GlobalExceptionHandler globalExceptionHandler() {
            return new GlobalExceptionHandler();
        }

    }
}
