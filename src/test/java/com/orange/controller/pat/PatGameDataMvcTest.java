package com.orange.controller.pat;

import com.orange.common.context.OAuthTokenResolver;
import com.orange.common.exception.AkAccountExceptionHandler;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.common.util.PatUtil;
import com.orange.entity.dto.pat.PatPayload;
import com.orange.entity.vo.akoperator.AkAccountVO;
import com.orange.entity.vo.efplayer.EfAccountVO;
import java.util.List;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
        mvc.perform(request).andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data").isEmpty());
        if (route.contains("明日方舟")) profile("Arknights", "7001_1", "manual", scope);
        else profile("Arknights:Endfield", "Role", "1", scope);
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        verifyNoInteractions(context.getBean(OAuthTokenResolver.class));
    }

    static Stream<Arguments> newRoutes() {
        return Stream.of(
                Arguments.of("列出明日方舟账号", get(AK), "gama-data.read"),
                Arguments.of("列出终末地角色", get("/pat/ef-accounts"), "gama-data.read"));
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

    private void profile(String game, String uid, String qualifier, String scope) {
        var payload = new PatPayload();
        payload.setGameCode(game);
        payload.setGameUid(uid);
        if ("Arknights".equals(game)) payload.setSource(qualifier);
        else payload.setServerId(qualifier);
        when(patService.resolve(PAT)).thenReturn(new PatPrincipal(UID, "pat-app", scope, payload, true, () -> true));
    }

    private void check(MockHttpServletRequestBuilder request, int code) throws Exception {
        mvc.perform(request.header("TCL-Token", PAT)).andExpect(jsonPath("$.code").value(code));
    }

    @Test
    void restrictedListsAndReadsMatchExactGameUidAndSource() throws Exception {
        var service = context.getBean(AkAccountService.class);
        var selected = new AkAccountVO();
        selected.setAkUid("7001_1");
        selected.setSource("manual");
        var other = new AkAccountVO();
        other.setAkUid("7001_1");
        other.setSource("skland");
        when(service.listBoundAccounts(UID)).thenReturn(List.of(other, selected));
        profile("Arknights", "7001_1", "manual", "gama-data.read");
        mvc.perform(get(AK).header("TCL-Token", PAT)).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].source").value("manual"));
        check(get(AK + "/operators"), 200);
        verify(service).listOperators(UID, "7001_1", "manual");
        check(get(AK + "/operators").param("akUid", "7001_1").param("source", "skland"), 90020);
        check(get(AK + "/operators").param("akUid", "7001_2").param("source", "manual"), 90020);
        check(get(AK + "/operators").param("source", "manual"), 90020);
        check(get("/pat/ef-accounts"), 90020);
        check(get("/pat/ef-accounts/player-data"), 90020);
        verifyNoInteractions(context.getBean(EfPlayerDataService.class));
    }

    @Test
    void endfieldListFiltersByServerAndRejectsOtherGame() throws Exception {
        var service = context.getBean(EfPlayerDataService.class);
        var selected = new EfAccountVO();
        selected.setRoleId("Role");
        selected.setServerId("1");
        var other = new EfAccountVO();
        other.setRoleId("Role");
        other.setServerId("2");
        when(service.listBoundAccounts(UID)).thenReturn(List.of(other, selected));
        profile("Arknights:Endfield", "Role", "1", "gama-data.read");
        mvc.perform(get("/pat/ef-accounts").header("TCL-Token", PAT))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].serverId").value("1"));
        check(get(AK), 90020);
        check(get(AK + "/operators"), 90020);
        verifyNoInteractions(context.getBean(AkAccountService.class));
    }

    @Test
    void uploadsUseActualDestinationAndStillRequireWriteScope() throws Exception {
        String path = AK + "/operators/save";
        String manual = """
                {"source":"manual","subaccountInfo":{"subaccountUid":"7001_1"},"operators":[{"id":"amiya"}]}
                """;
        String skland = """
                {"source":"skland","playerInfo":{"akUid":"7001_1"},"operators":[{"id":"amiya"}]}
                """;
        profile("Arknights", "7001_1", "manual", "gama-data.read");
        check(post(path).contentType("application/json").content(manual), 80008);
        profile("Arknights", "7001_1", "manual", "gama-data.write");
        check(get(AK), 80008);
        check(post(path).contentType("application/json").content(skland), 90020);
        check(post(path).contentType("application/json").content(manual.replace("7001_1", "7001_2")), 90020);
        check(post("/pat/ef-accounts/player-data/save").contentType("application/json")
                .content("""
                         {"roleId":"7001_1","serverId":"1","playerData":{}}
                         """), 90020);
        verifyNoInteractions(context.getBean(AkAccountService.class), context.getBean(EfPlayerDataService.class));
        check(post(path).contentType("application/json").content(manual), 200);
        profile("Arknights", "7001_1", "skland", "gama-data.read,gama-data.write");
        check(post(path).contentType("application/json").content(skland.replace("7001_1", "7001_2")), 90020);
        check(post(path).contentType("application/json").content(skland), 200);
    }

    @Test
    void gameOnlyPayloadCannotReadOtherGameOrWriteEitherGame() throws Exception {
        var payload = new PatPayload();
        payload.setGameCode("Arknights");
        when(patService.resolve(PAT)).thenReturn(new PatPrincipal(UID, "app",
                "gama-data.read,gama-data.write", payload, true, () -> true));
        check(get("/pat/ef-accounts"), 90020);
        check(get("/pat/ef-accounts/player-data"), 90020);
        check(post(AK + "/operators/save").contentType("application/json").content("""
                {"source":"skland","playerInfo":{"akUid":"42"},"operators":[{"id":"amiya"}]}
                """), 90020);
        check(post("/pat/ef-accounts/player-data/save").contentType("application/json").content("""
                {"roleId":"42","serverId":"1","playerData":{}}
                """), 90020);
        verifyNoInteractions(context.getBean(AkAccountService.class), context.getBean(EfPlayerDataService.class));
        check(get(AK), 200);
    }

    private void authorize(String scope) {
        when(patService.resolve(PAT)).thenReturn(new PatPrincipal(UID, "pat-app", scope, null, true, () -> true));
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
