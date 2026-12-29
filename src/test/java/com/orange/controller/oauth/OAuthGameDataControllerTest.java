package com.orange.controller.oauth;

import com.orange.common.context.UserContext;
import com.orange.common.exception.BusinessException;
import com.orange.common.exception.AkAccountExceptionHandler;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.controller.user.AkAccountController;
import com.orange.entity.dto.akoperator.OperatorSaveRequest;
import com.orange.entity.vo.akoperator.AkAccountVO;
import com.orange.entity.vo.akoperator.AkProfileCreateResultVO;
import com.orange.entity.vo.akoperator.OperatorListVO;
import com.orange.service.AkAccountService;
import com.orange.service.AkOperatorStateCustomService;
import com.orange.service.EfPlayerDataService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.lang.reflect.Method;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** OAuth 游戏数据控制器权限边界测试。 */
class OAuthGameDataControllerTest {

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void accountReadRejectsTokenWithoutGameDataReadScope() {
        AkAccountService accountService = mock(AkAccountService.class);
        AkOperatorStateCustomService customService = mock(AkOperatorStateCustomService.class);
        OAuthAkAccountController controller = new OAuthAkAccountController(accountService, customService);
        UserContext.set(7L, null, "gama-data.write");

        BusinessException exception = assertThrows(BusinessException.class, controller::listAccounts);

        assertEquals(80008, exception.getCode());
        verify(accountService, never()).listBoundAccounts(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/user/ak-accounts", "/oauth2/ak-accounts"})
    void accountListExposesSourceWithoutOrigin(String path) throws Exception {
        var accounts = mock(AkAccountService.class);
        var customService = mock(AkOperatorStateCustomService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new AkAccountController(accounts, customService),
                        new OAuthAkAccountController(accounts, customService))
                .setControllerAdvice(new AkAccountExceptionHandler()).build();
        UserContext.set(7L, null, "gama-data.read");
        var profile = new AkAccountVO();
        profile.setAkUid("7_1");
        profile.setSource("third_party");
        when(accounts.listBoundAccounts(7L)).thenReturn(List.of(profile));

        mvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].source").value("third_party"))
                .andExpect(jsonPath("$.data[0].origin").doesNotHaveJsonPath());
    }

    @Test
    void gameRequestErrorsKeepHttp200AndReturnDiagnostics() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new OAuthAkAccountController(
                        mock(AkAccountService.class), mock(AkOperatorStateCustomService.class)))
                .setControllerAdvice(new AkAccountExceptionHandler(), new GlobalExceptionHandler()).build();
        mvc.perform(post("/oauth2/ak-accounts/note/update").contentType(MediaType.TEXT_PLAIN).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void accountNotesRequireGameWriteAcrossGames() throws Exception {
        var accounts = mock(AkAccountService.class);
        var players = mock(EfPlayerDataService.class);
        var mvc = MockMvcBuilders.standaloneSetup(
                        new OAuthAkAccountController(accounts, mock(AkOperatorStateCustomService.class)),
                        new OAuthEfPlayerDataController(players))
                .setControllerAdvice(new AkAccountExceptionHandler(), new GlobalExceptionHandler()).build();

        UserContext.set(7L, null, "gama-data.read");
        mvc.perform(post("/oauth2/ak-accounts/note/update").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"akUid":"7_1","source":"custom","note":"主号"}
                                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(80008));
        UserContext.set(7L, null, "gama-data.read");
        mvc.perform(post("/oauth2/ef-accounts/note/update").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roleId":"Role","serverId":"1","note":"主号"}
                                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(80008));
        verifyNoInteractions(accounts, players);
    }

    @Test
    void accountWriteRequiresGameDataWriteScope() {
        AkAccountService accountService = mock(AkAccountService.class);
        AkOperatorStateCustomService customService = mock(AkOperatorStateCustomService.class);
        OAuthAkAccountController controller = new OAuthAkAccountController(accountService, customService);
        UserContext.set(7L, null, "gama-data.write");

        assertDoesNotThrow(() -> controller.saveOperators(new OperatorSaveRequest()));

        verify(accountService).saveOperators(eq(7L), any(OperatorSaveRequest.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/user/ak-accounts", "/oauth2/ak-accounts"})
    void gameAccountUploadRequiresSource(String prefix) throws Exception {
        var accounts = mock(AkAccountService.class);
        var customService = mock(AkOperatorStateCustomService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new AkAccountController(accounts, customService),
                        new OAuthAkAccountController(accounts, customService))
                .setControllerAdvice(new AkAccountExceptionHandler()).build();
        UserContext.set(7L, null, "gama-data.write");
        String path = prefix + "/operators/save";
        String body = "{\"playerInfo\":{\"akUid\":\"12345\"},\"operators\":[{\"id\":\"amiya\"}]}";

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.msg").value("source 不能为空"));
        verify(accounts, never()).saveOperators(any(), any());

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"skland\"," + body.substring(1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        verify(accounts).saveOperators(eq(7L), argThat(request -> "skland".equals(request.getSource())));
    }

    @ParameterizedTest
    @CsvSource({
            "/user/ak-accounts,custom", "/user/ak-accounts,third_party",
            "/oauth2/ak-accounts,custom", "/oauth2/ak-accounts,third_party"
    })
    void customUploadValidatesOnlyItsTargetAndRejectsExtraData(String prefix, String source) throws Exception {
        var accounts = mock(AkAccountService.class);
        var customService = mock(AkOperatorStateCustomService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new AkAccountController(accounts, customService),
                        new OAuthAkAccountController(accounts, customService))
                .setControllerAdvice(new AkAccountExceptionHandler()).build();
        UserContext.set(7L, null, "gama-data.write");
        String path = prefix + "/operators/save";
        String body = """
                {"source":"%s","operators":[{"id":"amiya"}]}
                """.formatted(source).trim();
        String targetedBody = "{\"subaccountInfo\":{\"subaccountUid\":\"7_1\"}," + body.substring(1);

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.msg").value("subaccountInfo.subaccountUid 不能为空"));
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"playerData\":\"not-empty\"," + targetedBody.substring(1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(10002));
        verify(accounts, never()).saveOperators(any(), any());

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"playerInfo\":{},\"items\":[],\"skins\":[],\"playerData\":\"\","
                                + targetedBody.substring(1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        verify(accounts).saveOperators(eq(7L), argThat(request -> source.equals(request.getSource())
                && "7_1".equals(request.getSubaccountInfo().getSubaccountUid())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/user/ak-accounts", "/oauth2/ak-accounts"})
    void standaloneCustomUploadIsRemoved(String prefix) throws Exception {
        var accounts = mock(AkAccountService.class);
        var customService = mock(AkOperatorStateCustomService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new AkAccountController(accounts, customService),
                new OAuthAkAccountController(accounts, customService)).build();

        mvc.perform(post(prefix + "/custom-operators/save")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subaccountUid\":\"7_1\",\"operators\":[{\"id\":\"amiya\"}]}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void userAndOauthOperatorReadRoutesUseAkUidQueryParameter() throws NoSuchMethodException {
        assertAccountRoutes(AkAccountController.class, false);
        assertAccountRoutes(OAuthAkAccountController.class, true);
    }

    @Test
    void oauthOperatorReadRejectsMissingAndBlankQueryParameters() throws Exception {
        var accounts = mock(AkAccountService.class);
        var customService = mock(AkOperatorStateCustomService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new OAuthAkAccountController(accounts, customService))
                .setControllerAdvice(new AkAccountExceptionHandler()).build();
        UserContext.set(7L, null, "gama-data.read");
        String path = "/oauth2/ak-accounts/operators";

        mvc.perform(get(path).param("source", "custom"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(10002));
        mvc.perform(get(path).param("akUid", "12345"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(10002));
        mvc.perform(get(path).param("akUid", "").param("source", "custom"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(10002));
        mvc.perform(get(path).param("akUid", "12345").param("source", "  "))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(10002));

        verify(accounts, never()).listOperators(any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({"12345,skland", "7_1,custom", "7_1,third_party"})
    void oauthOperatorReadUsesExplicitAccountAndSource(String akUid, String source) throws Exception {
        var accounts = mock(AkAccountService.class);
        var customService = mock(AkOperatorStateCustomService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new OAuthAkAccountController(accounts, customService))
                .setControllerAdvice(new AkAccountExceptionHandler()).build();
        UserContext.set(7L, null, "gama-data.read");
        when(accounts.listOperators(7L, akUid, source)).thenReturn(new OperatorListVO(akUid, List.of()));

        mvc.perform(get("/oauth2/ak-accounts/operators").param("akUid", akUid).param("source", source))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.akUid").value(akUid));
        verify(accounts).listOperators(7L, akUid, source);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/user/ak-accounts", "/oauth2/ak-accounts"})
    void profileEndpointsValidateRequestsAndUseAuthenticatedOwner(String prefix) throws Exception {
        var accounts = mock(AkAccountService.class);
        var customService = mock(AkOperatorStateCustomService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new AkAccountController(accounts, customService),
                        new OAuthAkAccountController(accounts, customService))
                .setControllerAdvice(new AkAccountExceptionHandler()).build();
        UserContext.set(7L, null, "gama-data.read");
        if (prefix.startsWith("/oauth2")) {
            mvc.perform(delete(prefix + "/profiles").param("akUid", "123456789").param("source", "skland"))
                    .andExpect(jsonPath("$.code").value(80008));
            verify(accounts, never()).deleteProfile(any(), any(), any(), any());
        }
        UserContext.set(7L, null, "gama-data.write");
        when(customService.createProfile(7L, "7_9", "import", "主号"))
                .thenReturn(new AkProfileCreateResultVO("7_9", "import"));
        when(customService.createProfile(7L, "7_1", null, null))
                .thenReturn(new AkProfileCreateResultVO("7_1", "custom"));
        mvc.perform(post(prefix + "/profiles").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subaccountUid\":\"7_9\",\"source\":\"import\",\"note\":\"主号\"}"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.subaccountUid").value("7_9"))
                .andExpect(jsonPath("$.data.source").value("import"));
        verify(customService).createProfile(7L, "7_9", "import", "主号");
        mvc.perform(post(prefix + "/profiles").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subaccountUid\":\"7_1\"}"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.subaccountUid").value("7_1"))
                .andExpect(jsonPath("$.data.source").value("custom"));
        verify(customService).createProfile(7L, "7_1", null, null);
        when(customService.createProfile(7L, null, null, null))
                .thenReturn(new AkProfileCreateResultVO("7_0", "custom"));
        mvc.perform(post(prefix + "/profiles").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.subaccountUid").value("7_0"));
        mvc.perform(post(prefix + "/profiles").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subaccountUid\":\"7_2\",\"note\":\"" + "a".repeat(256) + "\"}"))
                .andExpect(jsonPath("$.code").value(10002));
        mvc.perform(post(prefix + "/default/update").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"third_party\",\"akUid\":\"7_1\"}"))
                .andExpect(jsonPath("$.code").value(200));
        verify(accounts).setDefaultSource(7L, "7_1", "third_party");
        mvc.perform(delete(prefix + "/profiles").param("subaccountUid", "7_1"))
                .andExpect(jsonPath("$.code").value(200));
        verify(accounts).deleteProfile(7L, null, null, "7_1");
        mvc.perform(delete(prefix + "/profiles").param("akUid", "123456789").param("source", "skland"))
                .andExpect(jsonPath("$.code").value(200));
        verify(accounts).deleteProfile(7L, "123456789", "skland", null);
    }

    private void assertAccountRoutes(Class<?> controllerClass, boolean queryParametersRequired) throws NoSuchMethodException {
        Method read = controllerClass.getDeclaredMethod("listOperators", String.class, String.class);
        Method save = controllerClass.getDeclaredMethod("saveOperators", OperatorSaveRequest.class);

        assertEquals("/operators", read.getAnnotation(GetMapping.class).value()[0]);
        assertEquals("/operators/save", save.getAnnotation(PostMapping.class).value()[0]);
        assertEquals("akUid", read.getParameters()[0].getAnnotation(RequestParam.class).value());
        assertEquals("source", read.getParameters()[1].getAnnotation(RequestParam.class).value());
        assertEquals(queryParametersRequired, read.getParameters()[0].getAnnotation(RequestParam.class).required());
        assertEquals(queryParametersRequired, read.getParameters()[1].getAnnotation(RequestParam.class).required());
    }
}
