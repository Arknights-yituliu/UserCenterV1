package com.orange.interceptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.context.UserContext;
import com.orange.common.context.PatContext;
import com.orange.service.PatPrincipal;
import com.orange.common.exception.AkAccountExceptionHandler;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.controller.oauth.OAuthAkAccountController;
import com.orange.controller.oauth.OAuthEfPlayerDataController;
import com.orange.controller.pat.PatAkAccountController;
import com.orange.controller.pat.PatEfPlayerDataController;
import com.orange.controller.user.AkAccountController;
import com.orange.controller.user.EfPlayerDataController;
import com.orange.entity.dto.akoperator.OperatorSaveRequest;
import com.orange.entity.po.EfPlayerData;
import com.orange.mapper.ef.EfAccountBindingMapper;
import com.orange.mapper.ef.EfPlayerDataMapper;
import com.orange.mapper.ef.EfProfileDeletionMapper;
import com.orange.service.AkAccountService;
import com.orange.service.AkOperatorStateCustomService;
import com.orange.service.EfPlayerDataService;
import com.orange.service.PatService;
import com.orange.service.impl.EfPlayerDataServiceImpl;
import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 验证两款游戏的六个入口共用上传名额，且各自执行对应的大小限制。 */
@SpringJUnitWebConfig
class GameUploadMvcTest {

    private static final String AK_SAVE = "/ak-accounts/operators/save";
    private static final String AK_VALID = """
            {"source":"skland","playerInfo":{"akUid":"ak"},"operators":[{"id":"char_1"}]}""";
    private static final int AK_BODY_LIMIT = 10 * 1024 * 1024;
    private static final String SAVE = "/ef-accounts/player-data/save";
    private static final String VALID = "{\"roleId\":\"r\",\"serverId\":\"1\",\"playerData\":{}}";
    private static final int SNAPSHOT_LIMIT = 2 * 1024 * 1024;
    private static final int BODY_LIMIT = SNAPSHOT_LIMIT + 4096;

    @Configuration
    @EnableWebMvc
    @Import({WebConfig.class, GameUploadBodyAdvice.class, AkAccountExceptionHandler.class,
            AkAccountController.class, OAuthAkAccountController.class, PatAkAccountController.class,
            GlobalExceptionHandler.class, EfPlayerDataController.class, OAuthEfPlayerDataController.class,
            PatEfPlayerDataController.class, EfPlayerDataServiceImpl.class, ObjectMapper.class})
    static class TestConfig {}

    @MockBean UserAuthInterceptor user;
    @MockBean OAuthAuthInterceptor oauth;
    @MockBean PatAuthInterceptor pat;
    @MockBean AkAccountService accounts;
    @MockBean AkOperatorStateCustomService custom;
    @MockBean EfAccountBindingMapper bindings;
    @MockBean EfPlayerDataMapper data;
    @MockBean EfProfileDeletionMapper deletions;
    @MockBean PatService pats;
    @MockBean StringRedisTemplate redis;
    @MockBean ValueOperations<String, String> values;
    @Autowired EfPlayerDataService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp(@Autowired WebApplicationContext context) {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(user.preHandle(any(), any(), any())).thenReturn(true);
        when(oauth.preHandle(any(), any(), any())).thenReturn(true);
        when(pat.preHandle(any(), any(), any())).thenAnswer(call -> {
            jakarta.servlet.http.HttpServletRequest req = call.getArgument(0);
            boolean ak = req.getRequestURI().endsWith(AK_SAVE);
            var payload = new com.orange.entity.dto.pat.PatPayload();
            payload.setGameCode(ak ? "Arknights" : "Arknights:Endfield");
            payload.setGameUid(ak ? "ak" : "r");
            if (ak) payload.setSource("skland");
            else payload.setServerId("1");
            PatContext.set(new PatPrincipal(1L, null, "gama-data.write", payload, true, () -> true));
            return true;
        });
        org.mockito.Mockito.doAnswer(call -> {
            PatContext.clear();
            return null;
        }).when(pat).afterCompletion(any(), any(), any(), any());
        when(bindings.lockBindingId("r", "1", 1L)).thenReturn(1L);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
        UserContext.set(1L, null, "gama-data.write");
    }

    @AfterEach
    void clearContext() {
        PatContext.clear();
        UserContext.clear();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/user", "/oauth2", "/pat"})
    void acceptsAllThreeArraysAtTheirLimits(String prefix) throws Exception {
        String body = """
                {"source":"skland","playerInfo":{"akUid":"ak"},
                 "operators":[%s],"items":[%s],"skins":[%s]}"""
                .formatted(entries("operators", 1000), entries("items", 3000), entries("skins", 2000));
        mvc.perform(post(prefix + AK_SAVE).contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        var request = ArgumentCaptor.forClass(OperatorSaveRequest.class);
        verify(accounts).saveOperators(eq(1L), request.capture());
        assertThat(request.getValue().getOperators()).hasSize(1000);
        assertThat(request.getValue().getItems()).hasSize(3000);
        assertThat(request.getValue().getSkins()).hasSize(2000);
    }

    @ParameterizedTest
    @CsvSource({"/user,operators,1000", "/oauth2,items,3000", "/pat,skins,2000"})
    void rejectsBeforeParsingFirstExcessElement(String prefix, String field, int limit) throws Exception {
        // 第一个超额元素内故意放入非法 JSON，若继续解析就会收到格式错误而非条数错误。
        String body = "{\"" + field + "\":[" + entries(field, limit) + ",{!";
        mvc.perform(post(prefix + AK_SAVE).contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.msg").value(field + " 不能超过" + limit + "条"));
        verifyNoInteractions(accounts, custom, values);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"operators\":[{}],\"operators\":[{}]", "\"skins\":[null]", "\"items\":[null]"})
    void rejectsRepeatedArraysAndNullElements(String fields) throws Exception {
        mvc.perform(post("/pat" + AK_SAVE).contentType(APPLICATION_JSON).content("{" + fields + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(10002));
        verifyNoInteractions(accounts);
    }

    @Test
    void enforcesAkBodyLimitWithAndWithoutDeclaredLength() throws Exception {
        var declared = new ByteArrayInputStream(AK_VALID.getBytes(UTF_8));
        upload("/user" + AK_SAVE, declared, AK_BODY_LIMIT + 1, 10002);
        assertThat(declared.available()).isEqualTo(AK_VALID.length());
        byte[] body = (AK_VALID + " ".repeat(AK_BODY_LIMIT + 2 - AK_VALID.length())).getBytes(UTF_8);
        var chunked = new ByteArrayInputStream(body);
        upload("/pat" + AK_SAVE, chunked, -1, 10002);
        assertThat(chunked.available()).isOne();
        verifyNoInteractions(accounts, custom, values);
        upload("/oauth2" + AK_SAVE, new ByteArrayInputStream(body, 0, AK_BODY_LIMIT), -1, 200);
        verify(accounts).saveOperators(eq(1L), any());
    }

    private String entries(String field, int count) {
        String template = switch (field) {
            case "operators" -> "{\"id\":\"char_%d\"}";
            case "items" -> "{\"itemId\":\"item_%d\",\"count\":1}";
            case "skins" -> "{\"skinId\":\"skin_%d\"}";
            default -> throw new IllegalArgumentException(field);
        };
        var entries = new java.util.StringJoiner(",");
        for (int i = 0; i < count; i++) {
            entries.add(template.formatted(i));
        }
        return entries.toString();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/user", "/oauth2", "/pat"})
    void rejectsOversizedDeclarationWithoutReadingAndCountsChunkedTail(String prefix) throws Exception {
        var declared = new ByteArrayInputStream(VALID.getBytes(UTF_8));
        upload(prefix + SAVE, declared, BODY_LIMIT + 1, 10002);
        assertThat(declared.available()).isEqualTo(VALID.length());

        var chunked = new ByteArrayInputStream((VALID + " ".repeat(BODY_LIMIT)).getBytes(UTF_8));
        upload(prefix + SAVE, chunked, -1, 10002);
        assertThat(chunked.available()).isEqualTo(VALID.length() - 1);
        verifyNoInteractions(values, bindings, data);
    }

    @Test
    void checksActualBytesEvenWithUnderstatedLengthBeforeJsonParsing() throws Exception {
        // 非法 JSON 的首字节不应先触发 OAuth 格式错误 10001。
        var input = new ByteArrayInputStream(new byte[BODY_LIMIT + 2]);
        upload("/oauth2" + SAVE, input, 10, 10002);
        assertThat(input.available()).isEqualTo(1);
        verifyNoInteractions(values, bindings, data);
    }

    @Test
    void savesAndReadsBackExactUtf8LimitWithFullEnvelope() throws Exception {
        String role = "R".repeat(32);
        String server = "1".repeat(16);
        String name = "服".repeat(64);
        String snapshot = snapshot(SNAPSHOT_LIMIT);
        String body = """
                {"roleId":"%s","serverId":"%s","serverType":"%s","serverName":"%s","nickName":"%s","playerData":%s}"""
                .formatted(role, server, name, name, name, snapshot);
        assertThat(body.getBytes(UTF_8).length).isEqualTo(SNAPSHOT_LIMIT + 711);
        body += " ".repeat(BODY_LIMIT - body.getBytes(UTF_8).length);
        upload("/oauth2" + SAVE, new ByteArrayInputStream(body.getBytes(UTF_8)), -1, 200);

        var saved = ArgumentCaptor.forClass(String.class);
        verify(data).upsertPlayerData(eq(role), eq(server), saved.capture(), any());
        EfPlayerData row = new EfPlayerData();
        row.setPlayerData(saved.getValue());
        when(bindings.countBinding(role, server, 1L)).thenReturn(1);
        when(data.selectByRoleAndServer(role, server)).thenReturn(row);
        assertThat(service.getPlayerData(1L, role, server).getPlayerData().toString()).isEqualTo(snapshot);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/user", "/oauth2", "/pat"})
    void rejectsMissingOrBlankServerBeforeSaving(String prefix) throws Exception {
        for (String field : new String[]{"", "\"serverId\":null,", "\"serverId\":\"\",", "\"serverId\":\"   \","}) {
            String body = "{\"roleId\":\"r\"," + field + "\"playerData\":{}}";
            mvc.perform(post(prefix + SAVE).contentType(APPLICATION_JSON).content(body))
                    .andExpect(status().is("/user".equals(prefix) ? 200 : 400))
                    .andExpect(jsonPath("$.code").value(10002))
                    .andExpect(jsonPath("$.msg").value("serverId不能为空"));
        }
        verifyNoInteractions(values, bindings, data);
    }

    @Test
    void rejectsSnapshotOneByteOverLimitEvenWhenEnvelopeFits() throws Exception {
        String body = "{\"roleId\":\"r\",\"serverId\":\"1\",\"playerData\":" + snapshot(SNAPSHOT_LIMIT + 1) + "}";
        mvc.perform(post("/pat" + SAVE).contentType(APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.msg").value("玩家数据不能超过2MB"));
        verifyNoInteractions(values, bindings, data);
    }

    @Test
    void releasesSlotAfterReadTimeoutAndMalformedJson() throws Exception {
        for (int i = 0; i < 4; i++) {
            InputStream slow = mock(InputStream.class);
            when(slow.read()).thenReturn((int) '{').thenThrow(new SocketTimeoutException());
            upload("/pat" + SAVE, slow, -1, 10001);
            upload("/user" + SAVE, new ByteArrayInputStream("{".getBytes(UTF_8)), -1, 10002);
        }
        verifyNoInteractions(values, bindings, data);
        upload("/oauth2" + SAVE, new ByteArrayInputStream(VALID.getBytes(UTF_8)), -1, 200);
    }

    @Test
    void sharesFourSlotsByDefaultAndRecoversAfterWaitTimeout() throws Exception {
        var writing = new CountDownLatch(4);
        var finish = new CountDownLatch(1);
        when(data.upsertPlayerData(anyString(), anyString(), anyString(), any())).thenAnswer(call -> {
            writing.countDown();
            assertThat(finish.await(10, TimeUnit.SECONDS)).isTrue();
            return 1;
        });
        var workers = Executors.newFixedThreadPool(4);
        try {
            var active = new ArrayList<Future<ResultActions>>();
            for (int i = 0; i < 4; i++) {
                String body = "{\"roleId\":\"r%d\",\"serverId\":\"1\",\"playerData\":{}}".formatted(i);
                active.add(workers.submit(() -> {
                    UserContext.set(1L, null, null);
                    try {
                        return mvc.perform(post("/user" + SAVE).contentType(APPLICATION_JSON).content(body));
                    } finally {
                        UserContext.clear();
                    }
                }));
            }
            assertThat(writing.await(5, TimeUnit.SECONDS)).isTrue();
            for (String path : new String[]{"/oauth2" + SAVE, "/pat" + SAVE,
                    "/user" + AK_SAVE, "/oauth2" + AK_SAVE, "/pat" + AK_SAVE}) {
                var unread = new ByteArrayInputStream(VALID.getBytes(UTF_8));
                upload(path, unread, -1, 30008);
                assertThat(unread.available()).isEqualTo(VALID.length());
            }
            finish.countDown();
            for (var request : active) {
                request.get(5, TimeUnit.SECONDS).andExpect(jsonPath("$.code").value(200));
            }
            upload("/pat" + AK_SAVE, new ByteArrayInputStream(AK_VALID.getBytes(UTF_8)), -1, 200);
            upload("/pat" + SAVE, new ByteArrayInputStream(VALID.getBytes(UTF_8)), -1, 200);
        } finally {
            finish.countDown();
            workers.shutdownNow();
        }
    }

    private String snapshot(int bytes) {
        // 让四字节字符跨过 UTF-8 计量缓冲区的边界。
        String prefix = "{\"name\":\"" + "x".repeat(8182) + "🌍玩家";
        return prefix + "x".repeat(bytes - prefix.getBytes(UTF_8).length - 2) + "\"}";
    }

    private void upload(String path, InputStream input, int length, int code) throws Exception {
        mvc.perform(context -> {
            var request = new MockHttpServletRequest(context, "POST", path) {
                @Override public int getContentLength() { return length; }
                @Override public long getContentLengthLong() { return length; }
                @Override public ServletInputStream getInputStream() { return new DelegatingServletInputStream(input); }
            };
            request.setContentType(APPLICATION_JSON.toString());
            if (length < 0) {
                request.addHeader("Transfer-Encoding", "chunked");
            }
            return request;
        }).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(code));
    }
}
