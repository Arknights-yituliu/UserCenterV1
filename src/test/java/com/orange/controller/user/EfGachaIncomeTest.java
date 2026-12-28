package com.orange.controller.user;

import com.orange.common.context.UserContext;
import com.orange.service.EfGachaIncomeService;
import com.orange.mapper.ef.EfAccountBindingMapper;
import com.orange.common.exception.BusinessException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.orange.mapper.ef.EfGachaIncomeMapper;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class EfGachaIncomeTest {
    @Test
    void appendOnlyHistoryIsSharedOnlyByBoundDomesticUsers() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:income;MODE=MySQL");
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), ds));
        config.addMapper(EfGachaIncomeMapper.class);
        config.addMapper(EfAccountBindingMapper.class);
        try (var session = new SqlSessionFactoryBuilder().build(config).openSession(true)) {
            session.getConnection().createStatement().execute("""
                    CREATE TABLE ef_account_binding(id BIGINT PRIMARY KEY, owner_uid BIGINT, role_id VARCHAR(32),
                    server_id VARCHAR(16), source VARCHAR(32), UNIQUE(role_id, server_id, owner_uid));
                    INSERT INTO ef_account_binding VALUES (10,1,'sample','1','pool'),(11,2,'sample','1','pool'),
                    (12,1,'sample','2','pool');
                    CREATE TABLE ef_gacha_income(role_id VARCHAR(32),
                    resource_type VARCHAR(16), event_time BIGINT, amount BIGINT, source VARCHAR(128),
                    seq_id VARCHAR(128), create_time TIMESTAMP, PRIMARY KEY(role_id, resource_type, seq_id))
                    """);
            var api = new EfGachaIncomeController(new EfGachaIncomeService(session.getMapper(EfGachaIncomeMapper.class),
                    session.getMapper(EfAccountBindingMapper.class)), org.mockito.Mockito.mock(com.orange.service.EfIncomeSync.class));
            var mvc = MockMvcBuilders.standaloneSetup(api).build();
            String path = "/user/ef-gacha-income";
            String body = """
                    {"roleId":"sample","serverId":"1","records":[{"seqId":"seq0","key":"jade","time":%d,"amount":50,"source":"test"}]}
                    """.formatted(System.currentTimeMillis() - 60000);
            UserContext.set(1L, "test", "");
            mvc.perform(post(path + "/save").contentType("application/json")
                    .content(body.replace("seq0", "archived").replaceFirst("[0-9]{13}", "1600000000000")))
                    .andExpect(jsonPath("$.data").value(1));
            String row = body.substring(body.indexOf('[') + 1, body.indexOf(']'));
            // 同一用户、同服的第二角色，使用相同流水号但不同金额。
            session.getConnection().createStatement().execute(
                    "INSERT INTO ef_account_binding (id,owner_uid,role_id,server_id,source) VALUES (20,1,'another','1','pool')");
            mvc.perform(post(path + "/save").contentType("application/json")
                    .content(body.replace("sample", "another").replace("\"amount\":50", "\"amount\":99")))
                    .andExpect(jsonPath("$.data").value(1));
            String batch = body.replace(row, java.util.stream.IntStream.range(0, 501)
                    .mapToObj(i -> row.replace("seq0", "seq" + i))
                    .collect(java.util.stream.Collectors.joining(",")));
            mvc.perform(post(path + "/save").contentType("application/json").content(batch))
                    .andExpect(jsonPath("$.data").value(501));
            mvc.perform(get(path).param("roleId", "sample").param("serverId", "1"))
                    .andExpect(jsonPath("$.data.length()").value(501))
                    .andExpect(jsonPath("$.data[500].key").value("jade"));
            mvc.perform(post(path + "/save").contentType("application/json").content(body.replace("\"amount\":50", "\"amount\":-20")))
                    .andExpect(jsonPath("$.data").value(0));
            mvc.perform(post(path + "/save").contentType("application/json")
                    .content(body.replace("jade", "stone")))
                    .andExpect(jsonPath("$.data").value(1));
            mvc.perform(post(path + "/save").contentType("application/json").content(body.replace("jade", "mail")))
                    .andExpect(status().isBadRequest());
            mvc.perform(get(path).param("roleId", "sample").param("serverId", "1"))
                    .andExpect(jsonPath("$.data.length()").value(502))
                    .andExpect(jsonPath("$.data[?(@.seqId == 'seq0' && @.key == 'jade')].amount")
                            .value(org.hamcrest.Matchers.contains(50)));
            mvc.perform(get(path).param("roleId", "sample").param("serverId", "2"))
                    .andExpect(jsonPath("$.data").isEmpty());
            assertThatThrownBy(() -> mvc.perform(post(path + "/save").contentType("application/json")
                    .content(body.replace("sample", "unbound")))).hasRootCauseInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> mvc.perform(post(path + "/save").contentType("application/json")
                    .content(body.replace("\"1\"", "\"2\"")))).hasRootCauseInstanceOf(BusinessException.class);
            mvc.perform(get(path + "/keys").param("roleId", "sample").param("serverId", "1"))
                    .andExpect(jsonPath("$.data.length()").value(502))
                    .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.hasItems("jade:seq0", "stone:seq0")));
            mvc.perform(get(path).param("roleId", "another").param("serverId", "1"))
                    .andExpect(jsonPath("$.data.length()").value(1))
                    .andExpect(jsonPath("$.data[0].amount").value(99));
            UserContext.set(2L, "test", "");
            mvc.perform(get(path).param("roleId", "another").param("serverId", "1"))
                    .andExpect(jsonPath("$.data").isEmpty());
            mvc.perform(get(path).param("roleId", "sample").param("serverId", "1"))
                    .andExpect(jsonPath("$.data[0].amount").value(50));
            mvc.perform(post(path + "/save").contentType("application/json").content(body))
                    .andExpect(jsonPath("$.data").value(0));
            UserContext.set(1L, "test", "");
            mvc.perform(get(path).param("roleId", "sample").param("serverId", "1"))
                    .andExpect(jsonPath("$.data[0].amount").value(50));
            session.getConnection().createStatement().execute("DELETE FROM ef_account_binding WHERE id = 10");
            // 直接执行 JDBC 不会清理 MyBatis 的会话缓存，模拟解绑后的新请求。
            session.clearCache();
            mvc.perform(get(path + "/keys").param("roleId", "sample").param("serverId", "1"))
                    .andExpect(jsonPath("$.data").isEmpty());
            mvc.perform(get(path).param("roleId", "sample").param("serverId", "1"))
                    .andExpect(jsonPath("$.data").isEmpty());
            assertThatThrownBy(() -> mvc.perform(post(path + "/save").contentType("application/json")
                    .content(body))).hasRootCauseInstanceOf(BusinessException.class);
            UserContext.set(2L, "test", "");
            mvc.perform(get(path).param("roleId", "sample").param("serverId", "1"))
                    .andExpect(jsonPath("$.data[0].amount").value(50));
        } finally {
            UserContext.clear();
        }
    }
}
