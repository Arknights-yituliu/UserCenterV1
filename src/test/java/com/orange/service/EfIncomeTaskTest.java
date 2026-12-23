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
                    failure_reason VARCHAR(128), started BIGINT, finished BIGINT)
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
    void successIsOwnerScopedAndSurvivesServiceRecreation() {
        assertEquals("running", sync.status(1, "job").state());
        sync.sync(1, "job", "test", user);
        var reader = new EfIncomeSync(null, null, null, tasks);
        var status = reader.status(1, "job");
        assertEquals("done", status.state());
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
        try (var rows = session.getConnection().createStatement().executeQuery(
                "SELECT failure_reason, finished FROM ef_gacha_income_task")) {
            assertTrue(rows.next());
            assertEquals("拉取嵌晶玉失败 IOException", rows.getString(1));
            assertTrue(rows.getLong(2) >= status.started());
        }
    }

    @Test
    void earlyFailureAndAbandonedTasksAreTerminal() {
        sync.fail(1, "job", "角色验证失败");
        tasks.create(1, "old", 1);
        sync.expireResults();
        assertEquals("failed", sync.status(1, "job").state());
        assertEquals("failed", sync.status(1, "old").state());
        assertEquals(0, tasks.finish(1, "old", "done", null, 3, 1, System.currentTimeMillis()));
    }
}
