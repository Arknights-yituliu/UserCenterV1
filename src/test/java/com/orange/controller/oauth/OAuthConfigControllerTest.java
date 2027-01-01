package com.orange.controller.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.context.OAuthTokenResolver;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.common.util.RedisKeyUtil;
import com.orange.controller.user.UserConfigController;
import com.orange.interceptor.OAuthAuthInterceptor;
import com.orange.interceptor.UserAuthInterceptor;
import com.orange.service.UserConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class OAuthConfigControllerTest {
    private final UserConfigService service = mock(UserConfigService.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private MockMvc mvc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ValueOperations<String, String> records = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(records);
        mvc = MockMvcBuilders.standaloneSetup(new OAuthConfigController(service), new UserConfigController(service))
                .addMappedInterceptors(new String[]{"/oauth2/**"},
                        new OAuthAuthInterceptor(new OAuthTokenResolver(redis, json)))
                .addMappedInterceptors(new String[]{"/user/**"}, new UserAuthInterceptor(redis, json))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @ParameterizedTest
    @CsvSource({
            "config.read,200,80008", "config.write,80008,200",
            "'config.read,config.write',200,200", "all,200,200", "user.read,80008,80008"
    })
    void checksReadAndWriteIndependently(String scope, int read, int write) throws Exception {
        when(redis.opsForValue().get(RedisKeyUtil.oauthAccess("access"))).thenReturn(
                "{\"uid\":7,\"clientId\":\"app-a\",\"scope\":\"" + scope + "\"}");
        mvc.perform(get("/oauth2/config/list").param("category", "editor").param("client_id", "app-b")
                        .header("Authorization", "Bearer access"))
                .andExpect(jsonPath("$.code").value(read));
        mvc.perform(get("/oauth2/config/quota").header("Authorization", "Bearer access"))
                .andExpect(jsonPath("$.code").value(read));
        String body = """
                {"id":9,"category":"editor","version":"1","name":"test","config":{},"expectedHash":"%s"}
                """.formatted("a".repeat(64));
        for (String path : new String[]{"save", "save-if-match", "delete"}) {
            mvc.perform(post("/oauth2/config/" + path).header("Authorization", "Bearer access")
                            .contentType(MediaType.APPLICATION_JSON).content(path.equals("delete") ? "{\"id\":9}" : body))
                    .andExpect(jsonPath("$.code").value(write));
        }
        if (read == 200) {
            verify(service).listConfigs(7L, "app-a", "editor", null, null);
            verify(service).getQuota(7L);
        }
        if (write == 200) {
            verify(service).saveConfig(eq(7L), any());
            verify(service).saveConfigIfMatch(eq(7L), any());
            verify(service).deleteConfig(7L, 9L);
        }
        verifyNoMoreInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "tlc_pat_"})
    void neitherConfigRouteAcceptsPatCredentials(String prefix) throws Exception {
        String credential = prefix + "a".repeat(64);
        for (String path : new String[]{"/oauth2/config/list", "/user/config/list"}) {
            mvc.perform(get(path).param("category", "editor").header("Authorization", "Bearer " + credential))
                    .andExpect(jsonPath("$.code").value(80001));
        }
        verify(redis.opsForValue()).get(RedisKeyUtil.oauthAccess(credential));
        verify(redis.opsForValue()).get(RedisKeyUtil.token(credential));
        verifyNoInteractions(service);
    }
}
