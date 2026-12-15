package com.orange.interceptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.context.UserContext;
import com.orange.common.exception.AkAccountExceptionHandler;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.controller.oauth.OAuthEfPlayerDataController;
import com.orange.controller.pat.PatEfPlayerDataController;
import com.orange.controller.user.EfPlayerDataController;
import com.orange.entity.po.EfPlayerData;
import com.orange.mapper.ef.EfAccountBindingMapper;
import com.orange.mapper.ef.EfPlayerDataMapper;
import com.orange.service.EfPlayerDataService;
import com.orange.service.impl.EfPlayerDataServiceImpl;
import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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

/** 使用生产 MVC 注册、三种控制器和真实保存服务，隔离凭证、数据库及 Redis。 */
@SpringJUnitWebConfig
class EfPlayerDataUploadMvcTest {

    private static final String SAVE = "/ef-accounts/player-data/save";
    private static final String VALID = "{\"roleId\":\"r\",\"playerData\":{}}";
    private static final int SNAPSHOT_LIMIT = 2 * 1024 * 1024;
    private static final int BODY_LIMIT = SNAPSHOT_LIMIT + 4096;

    @Configuration
    @EnableWebMvc
    @Import({WebConfig.class, EfPlayerDataBodyAdvice.class, AkAccountExceptionHandler.class,
            GlobalExceptionHandler.class, EfPlayerDataController.class, OAuthEfPlayerDataController.class,
            PatEfPlayerDataController.class, EfPlayerDataServiceImpl.class, ObjectMapper.class})
    static class TestConfig {}

    @MockBean UserAuthInterceptor user;
    @MockBean OAuthAuthInterceptor oauth;
    @MockBean PatAuthInterceptor pat;
    @MockBean EfAccountBindingMapper bindings;
    @MockBean EfPlayerDataMapper data;
    @MockBean StringRedisTemplate redis;
    @MockBean ValueOperations<String, String> values;
    @Autowired EfPlayerDataService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp(@Autowired WebApplicationContext context) {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(user.preHandle(any(), any(), any())).thenReturn(true);
        when(oauth.preHandle(any(), any(), any())).thenReturn(true);
        when(pat.preHandle(any(), any(), any())).thenReturn(true);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
        UserContext.set(1L, null, "endfield-data.write");
    }

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/user", "/oauth2", "/pat"})
    void rejectsOversizedDeclarationWithoutReadingAndCountsChunkedTail(String prefix) throws Exception {
        var declared = new ByteArrayInputStream(VALID.getBytes(UTF_8));
        upload(prefix, declared, BODY_LIMIT + 1, 10002);
        assertThat(declared.available()).isEqualTo(VALID.length());

        var chunked = new ByteArrayInputStream((VALID + " ".repeat(BODY_LIMIT)).getBytes(UTF_8));
        upload(prefix, chunked, -1, 10002);
        assertThat(chunked.available()).isEqualTo(VALID.length() - 1);
        verifyNoInteractions(values, bindings, data);
    }

    @Test
    void checksActualBytesEvenWithUnderstatedLengthBeforeJsonParsing() throws Exception {
        // 非法 JSON 的首字节不应先触发 OAuth 格式错误 10001。
        var input = new ByteArrayInputStream(new byte[BODY_LIMIT + 2]);
        upload("/oauth2", input, 10, 10002);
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
        upload("/oauth2", new ByteArrayInputStream(body.getBytes(UTF_8)), -1, 200);

        var saved = ArgumentCaptor.forClass(String.class);
        verify(data).upsertPlayerData(eq(role), eq(server), saved.capture(), any());
        EfPlayerData row = new EfPlayerData();
        row.setPlayerData(saved.getValue());
        when(bindings.countBinding(role, server, 1L)).thenReturn(1);
        when(data.selectByRoleAndServer(role, server)).thenReturn(row);
        assertThat(service.getPlayerData(1L, role, server).getPlayerData().toString()).isEqualTo(snapshot);
    }

    @Test
    void rejectsSnapshotOneByteOverLimitEvenWhenEnvelopeFits() throws Exception {
        String body = "{\"roleId\":\"r\",\"playerData\":" + snapshot(SNAPSHOT_LIMIT + 1) + "}";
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
            upload("/pat", slow, -1, 10001);
            upload("/user", new ByteArrayInputStream("{".getBytes(UTF_8)), -1, 10002);
        }
        verifyNoInteractions(values, bindings, data);
        upload("/oauth2", new ByteArrayInputStream(VALID.getBytes(UTF_8)), -1, 200);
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
                String body = "{\"roleId\":\"r%d\",\"playerData\":{}}".formatted(i);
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
            for (String prefix : new String[]{"/oauth2", "/pat"}) {
                var unread = new ByteArrayInputStream(VALID.getBytes(UTF_8));
                upload(prefix, unread, -1, 30008);
                assertThat(unread.available()).isEqualTo(VALID.length());
            }
            finish.countDown();
            for (var request : active) {
                request.get(5, TimeUnit.SECONDS).andExpect(jsonPath("$.code").value(200));
            }
            upload("/pat", new ByteArrayInputStream(VALID.getBytes(UTF_8)), -1, 200);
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

    private void upload(String prefix, InputStream input, int length, int code) throws Exception {
        mvc.perform(context -> {
            var request = new MockHttpServletRequest(context, "POST", prefix + SAVE) {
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
