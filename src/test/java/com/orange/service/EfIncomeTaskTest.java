package com.orange.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.exception.BusinessException;
import com.orange.entity.dto.efplayer.EfGachaIncomeEntry;
import com.orange.entity.dto.efpool.EfEndfieldUserInfoDTO;
import com.orange.mapper.ef.EfAccountBindingMapper;
import com.orange.mapper.ef.EfGachaIncomeTaskMapper;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EfIncomeTaskTest {
    private SqlSession session;
    private EfGachaIncomeTaskMapper tasks;
    private EfIncomeSync sync;
    private final EfEndfieldUserInfoDTO user = new EfEndfieldUserInfoDTO();

    @BeforeEach
    void setup() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:incomeTasks;MODE=MySQL");
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), ds));
        config.addMapper(EfGachaIncomeTaskMapper.class);
        session = new SqlSessionFactoryBuilder().build(config).openSession(true);
        session.getConnection().createStatement().execute("""
                CREATE TABLE ef_gacha_income_task(task_id VARCHAR(32) PRIMARY KEY, owner_uid BIGINT,
                    role_id VARCHAR(32), state VARCHAR(16), pages INT DEFAULT 0, inserted INT DEFAULT 0,
                    failure_reason VARCHAR(128), error_response LONGTEXT, started BIGINT, finished BIGINT)
                """);
        tasks = session.getMapper(EfGachaIncomeTaskMapper.class);
        var income = mock(EfGachaIncomeService.class);
        when(income.save(eq(1L), any())).thenReturn(1);
        sync = spy(new EfIncomeSync(income, mock(EfAccountBindingMapper.class), new ObjectMapper(), tasks));
        user.setRoleId("role");
        sync.register(1, "job");
        doReturn(new EfIncomeSync.Page(List.of(), "")).when(sync).fetch(anyInt(), anyString(), anyString(), any());
        doReturn(new EfIncomeSync.Page(List.of(new EfGachaIncomeEntry("seq", "stone", 1L, 5L, "test")), ""))
                .when(sync).fetch(1, "", "test", user);
    }

    @AfterEach
    void close() {
        session.close();
    }

    @Test
    void successIsOwnerScopedAndSurvivesServiceRecreation() throws Exception {
        assertEquals("running", sync.status(1, "job").state());
        sync.sync(1, "job", "test", user);
        var reader = new EfIncomeSync(null, null, null, tasks);
        var status = reader.status(1, "job");
        assertEquals("done", status.state());
        assertNull(errorResponse());
        assertEquals(3, status.pages());
        assertEquals(1, status.inserted());
        assertThrows(BusinessException.class, () -> reader.status(2, "job"));
        assertEquals(0, tasks.expire(Long.MAX_VALUE, System.currentTimeMillis()));
    }

    @Test
    void failureKeepsPartialCountsWithoutUpstreamMessage() throws Exception {
        doThrow(new IOException("private response")).when(sync).fetch(2, "", "test", user);
        sync.sync(1, "job", "test", user);
        var status = sync.status(1, "job");
        assertEquals("failed", status.state());
        assertEquals(1, status.inserted());
        assertNull(errorResponse());
        try (var rows = session.getConnection().createStatement().executeQuery(
                "SELECT failure_reason, finished FROM ef_gacha_income_task")) {
            assertTrue(rows.next());
            assertEquals("拉取嵌晶玉失败 IOException", rows.getString(1));
            assertTrue(rows.getLong(2) >= status.started());
        }
    }

    private String errorResponse() throws Exception {
        try (var rows = session.getConnection().createStatement().executeQuery(
                "SELECT error_response FROM ef_gacha_income_task WHERE task_id='job'")) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }

    private void failWithResponse(int httpStatus, String body) throws Exception {
        doAnswer(call -> sync.decode(httpStatus, body, "stone")).when(sync).fetch(1, "", "test", user);
        sync.sync(1, "job", "test", user);
        assertEquals("failed", sync.status(1, "job").state());
    }

    @Test
    void missingListRetainsStructureButMasksNestedValues() throws Exception {
        failWithResponse(200, """
                {"code":0,"msg":"登录已过期","data":{"records":[{"seqId":"private","uid":987654,
                "x-account-token":"private","Authorization":{"code":123}}],"cookie":"private"}}
                """);
        String saved = errorResponse();
        var snapshot = new ObjectMapper().readTree(saved);
        assertEquals("登录已过期", snapshot.path("msg").asText());
        assertTrue(snapshot.at("/data/records").isArray());
        assertEquals("***", snapshot.at("/data/records/0/Authorization").asText());
        assertFalse(saved.contains("private"));
        assertFalse(saved.contains("987654"));
        assertFalse(new ObjectMapper().writeValueAsString(sync.status(1, "job")).contains("records"));
    }

    @Test
    void httpErrorStillCapturesJson() throws Exception {
        failWithResponse(403, "{\"status\":403,\"msg\":\"Bearer private\"}");
        assertEquals("{\"status\":403,\"msg\":\"***\"}", errorResponse());
    }

    @Test
    void gatewayErrorRetainsRecognizedText() throws Exception {
        failWithResponse(502, "502 Bad Gateway");
        assertEquals("502 Bad Gateway", errorResponse());
    }

    @Test
    void malformedResponseDoesNotLeakContents() throws Exception {
        failWithResponse(200, "{\"token\":\"private");
        assertFalse(errorResponse().contains("private"));
    }

    @Test
    void oversizedResponseKeepsCodeAndValidJson() throws Exception {
        var json = new ObjectMapper();
        var root = json.createObjectNode().put("code", 400);
        for (int i = 0; i < 30; i++) {
            var record = root.putObject("record" + i);
            for (int k = 0; k < 40; k++) record.put("longFieldName" + k, "private");
        }
        failWithResponse(200, root.toString());
        var stored = json.readTree(errorResponse());
        assertTrue(stored.path("_truncated").asBoolean());
        assertEquals(400, stored.path("code").asInt());
    }

    @Test
    void unexpectedHtmlIsNotStoredVerbatim() throws Exception {
        failWithResponse(502, "<html>private</html>");
        assertTrue(errorResponse().contains("HTML"));
        assertFalse(errorResponse().contains("private"));
    }

    @Test
    void emptyResponseDoesNotCreateBody() throws Exception {
        failWithResponse(200, "");
        assertNull(errorResponse());
    }

    @Test
    void upstreamErrorCodeIsPersistedWithoutResponseTextInReason() throws Exception {
        failWithResponse(200, "{\"code\":1234,\"message\":\"private\"}");
        assertEquals("{\"code\":1234,\"message\":\"***\"}", errorResponse());
        try (var rows = session.getConnection().createStatement().executeQuery(
                "SELECT failure_reason FROM ef_gacha_income_task")) {
            assertTrue(rows.next());
            assertEquals("拉取源石失败 上游 code=1234", rows.getString(1));
        }
    }

    @Test
    void earlyFailureAndAbandonedTasksAreTerminal() {
        sync.fail(1, "job", "角色验证失败");
        tasks.create(1, "old", 1);
        sync.expireResults();
        assertEquals("failed", sync.status(1, "job").state());
        assertEquals("failed", sync.status(1, "old").state());
        assertEquals(0, tasks.finish(1, "old", "done", null, null, 3, 1, System.currentTimeMillis()));
    }
}
