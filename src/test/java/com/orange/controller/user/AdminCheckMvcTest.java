package com.orange.controller.user;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.common.util.RedisKeyUtil;
import com.orange.interceptor.AccountLifecycleWebConfig;
import com.orange.interceptor.OAuthAuthInterceptor;
import com.orange.interceptor.PatAuthInterceptor;
import com.orange.interceptor.UserAuthInterceptor;
import com.orange.interceptor.WebConfig;
import com.orange.mapper.user.UserInfoMapper;
import com.orange.service.AccountDeletionService;
import com.orange.service.EmailCodeService;
import com.orange.service.OAuthTokenService;
import com.orange.service.RevokeService;
import com.orange.service.impl.UserServiceImpl;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 使用实际会话拦截器和 MyBatis 查询，Redis 用模拟会话，数据库使用 H2。 */
@SpringJUnitWebConfig(AdminCheckMvcTest.Config.class)
@MockBean({OAuthAuthInterceptor.class, PatAuthInterceptor.class, OAuthTokenService.class,
        AccountDeletionService.class, EmailCodeService.class, RevokeService.class})
class AdminCheckMvcTest {
    private static final String PATH = "/user/admin/check";
    @MockBean private StringRedisTemplate redis;
    private MockMvc mvc;
    private JdbcTemplate jdbc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp(WebApplicationContext context) throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(RedisKeyUtil.token("admin"))).thenReturn("{\"uid\":9}");
        when(values.get(RedisKeyUtil.token("member"))).thenReturn("{\"uid\":10}");

        jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        jdbc.execute("SET MODE MySQL");
        String schema = Files.readString(Path.of("src/main/resources/db/schema-user.sql"));
        for (String table : List.of("user_info", "user_admin")) {
            int start = schema.indexOf("CREATE TABLE IF NOT EXISTS `" + table + "`");
            int end = schema.indexOf(") ENGINE", start);
            jdbc.execute(schema.substring(start, end + 1).replaceAll(" COMMENT '[^']*'", ""));
            jdbc.execute("TRUNCATE TABLE " + table);
        }
        jdbc.update("INSERT INTO user_info (uid) VALUES (9), (10)");
        jdbc.update("INSERT INTO user_admin (uid) VALUES (9)");
    }

    @Test
    void adminStatusReflectsRevocationWithoutRelogin() throws Exception {
        mvc.perform(get(PATH).header("Authorization", "Bearer admin"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data").value(true));
        jdbc.update("UPDATE user_admin SET enabled = 0 WHERE uid = 9");
        mvc.perform(get(PATH).header("Authorization", "Bearer admin"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data").value(false));
    }

    @Test
    void memberCannotOverrideSessionUid() throws Exception {
        mvc.perform(get(PATH).header("TCL-Token", "member").param("uid", "9"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data").value(false));
    }

    @Test
    void bannedAndDeletedAccountsLoseAdminAccess() throws Exception {
        jdbc.update("UPDATE user_info SET status = -1 WHERE uid = 9");
        mvc.perform(get(PATH).header("TCL-Token", "admin"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data").value(false));
        jdbc.update("DELETE FROM user_info WHERE uid = 9");
        mvc.perform(get(PATH).header("TCL-Token", "admin"))
                .andExpect(jsonPath("$.code").value(80001));
    }

    @Test
    void missingOrExpiredSessionIsRejected() throws Exception {
        mvc.perform(get(PATH)).andExpect(jsonPath("$.code").value(80001));
        mvc.perform(get(PATH).header("Authorization", "Bearer expired"))
                .andExpect(jsonPath("$.code").value(80001));
    }

    @TestConfiguration
    @EnableWebMvc
    @Import({WebConfig.class, AccountLifecycleWebConfig.class, UserAuthInterceptor.class,
            UserController.class, UserServiceImpl.class, GlobalExceptionHandler.class})
    static class Config {
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
        @Bean DataSource dataSource() {
            return new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        }
        @Bean UserInfoMapper users(DataSource source) throws Exception {
            MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            SqlSessionFactory sessions = factory.getObject();
            sessions.getConfiguration().addMapper(UserInfoMapper.class);
            return new SqlSessionTemplate(sessions).getMapper(UserInfoMapper.class);
        }
    }
}
