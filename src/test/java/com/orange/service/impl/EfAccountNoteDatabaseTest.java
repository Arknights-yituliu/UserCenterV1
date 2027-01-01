package com.orange.service.impl;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.context.UserContext;
import com.orange.common.context.PatContext;
import com.orange.service.PatPrincipal;
import com.orange.common.exception.AkAccountExceptionHandler;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.controller.oauth.OAuthEfPlayerDataController;
import com.orange.controller.pat.PatEfPlayerDataController;
import com.orange.controller.user.EfPlayerDataController;
import com.orange.mapper.ef.EfAccountBindingMapper;
import com.orange.mapper.ef.EfPlayerDataMapper;
import com.orange.mapper.ef.EfProfileDeletionMapper;
import com.orange.mapper.pat.TlcPatMapper;
import com.orange.service.EfPlayerDataService;
import com.orange.service.EfPoolRecordTaskService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitConfig(EfAccountNoteDatabaseTest.Config.class)
class EfAccountNoteDatabaseTest {
    private static final String LIST = "/user/ef-accounts";
    @Autowired private DataSource source;
    @Autowired private EfAccountBindingMapper bindings;
    @Autowired private EfPlayerDataMapper players;
    @Autowired private EfPlayerDataService service;
    private MockMvc mvc;
    private JdbcTemplate db;

    @BeforeEach
    void prepare() throws Exception {
        db = new JdbcTemplate(source);
        db.execute("SET MODE MySQL");
        db.execute("DROP TABLE IF EXISTS ef_account_binding");
        db.execute("DROP TABLE IF EXISTS ef_player_data");
        String schema = Files.readString(Path.of("src/main/resources/db/schema-ef.sql"));
        int start = schema.indexOf("CREATE TABLE IF NOT EXISTS `ef_account_binding`");
        int end = schema.indexOf(") ENGINE", start);
        db.execute(schema.substring(start, end + 1).replaceAll(" COMMENT '[^']*'", ""));
        db.execute("CREATE TABLE IF NOT EXISTS user_info (uid BIGINT PRIMARY KEY)");
        db.execute("MERGE INTO user_info KEY(uid) VALUES (1), (2)");
        db.update("""
                INSERT INTO ef_account_binding (owner_uid, role_id, server_id, note, update_time) VALUES
                (1, 'Role', '1', NULL, '2025-01-01 00:00:00'),
                (1, 'Role', '', '寻访', '2025-02-01 00:00:00'),
                (2, 'Role', '1', '他人备注', '2025-03-01 00:00:00'),
                (2, 'Role', '2', NULL, '2025-04-01 00:00:00')
                """);
        mvc = MockMvcBuilders.standaloneSetup(new EfPlayerDataController(service),
                        new OAuthEfPlayerDataController(service), new PatEfPlayerDataController(service))
                .setControllerAdvice(new AkAccountExceptionHandler(), new GlobalExceptionHandler()).build();
        UserContext.set(1L, null, "gama-data.read");
    }

    @AfterEach
    void clear() {
        PatContext.clear();
        UserContext.clear();
    }

    private ResultActions update(String body) throws Exception {
        return mvc.perform(post(LIST + "/note/update").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    @Test
    void updatesOnlyOwnExactBindingWithoutReorderingAndClearsToNull() throws Exception {
        var before = bindings.selectByOwnerOrderByUpdateTime(1L).get(1);
        for (int i = 0; i < 2; i++) {
            update("""
                    {"roleId":"Role","serverId":"1","note":"主号","ownerUid":2}
                    """).andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.roleId").value("Role"))
                    .andExpect(jsonPath("$.data.serverId").value("1"))
                    .andExpect(jsonPath("$.data.note").value("主号"));
        }
        mvc.perform(get(LIST)).andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].note").value("寻访"))
                .andExpect(jsonPath("$.data[1].roleId").value("Role"))
                .andExpect(jsonPath("$.data[1].serverId").value("1"))
                .andExpect(jsonPath("$.data[1].source").value("skland"))
                .andExpect(jsonPath("$.data[1].note").value("主号"));
        assertThat(bindings.selectByOwnerOrderByUpdateTime(1L).get(1).getUpdateTime()).isEqualTo(before.getUpdateTime());
        assertThat(bindings.selectByOwnerOrderByUpdateTime(2L).get(1).getNote()).isEqualTo("他人备注");
        mvc.perform(get("/oauth2/ef-accounts")).andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[1].note").doesNotHaveJsonPath());
        var payload = new com.orange.entity.dto.pat.PatPayload();
        payload.setGameCode("Arknights:Endfield");
        payload.setGameUid("Role");
        payload.setServerId("1");
        PatContext.set(new PatPrincipal(1L, null, "gama-data.read", payload, true, () -> true));
        mvc.perform(get("/pat/ef-accounts")).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].note").doesNotHaveJsonPath());
        PatContext.clear();
        update("""
                {"roleId":"Role","serverId":"1","note":""}
                """).andExpect(jsonPath("$.data.note").value(nullValue()));
        mvc.perform(get(LIST)).andExpect(jsonPath("$.data[1].note").hasJsonPath())
                .andExpect(jsonPath("$.data[1].note").value(nullValue()));
    }

    @Test
    void oauthUpdatesAndClearsOnlyTheTokenOwnersExistingBinding() throws Exception {
        String path = "/oauth2/ef-accounts/note/update";
        UserContext.set(1L, null, "gama-data.write");
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roleId":"Role","serverId":"1","note":"主号","ownerUid":2}
                                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.roleId").value("Role"))
                .andExpect(jsonPath("$.data.serverId").value("1"))
                .andExpect(jsonPath("$.data.note").value("主号"));
        assertThat(bindings.selectByOwnerOrderByUpdateTime(1L).get(1).getNote()).isEqualTo("主号");
        assertThat(bindings.selectByOwnerOrderByUpdateTime(2L).get(1).getNote()).isEqualTo("他人备注");

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roleId":"Role","serverId":"2","note":"未绑定"}
                                """))
                .andExpect(jsonPath("$.code").value(80008));
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roleId":"Role","serverId":"1"}
                                """))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10002));
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roleId":"Role","serverId":"1","note":""}
                                """))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.note").hasJsonPath())
                .andExpect(jsonPath("$.data.note").value(nullValue()));
        assertThat(bindings.selectByOwnerOrderByUpdateTime(1L).get(1).getNote()).isNull();
    }

    @Test
    void importsPreserveNotesOnPlayerAndPoolBindings() throws Exception {
        String note = "备".repeat(255);
        update("""
                {"roleId":"Role","serverId":"","note":"寻访备注"}
                """).andExpect(jsonPath("$.code").value(200));
        update("""
                {"roleId":"Role","serverId":"1","note":"%s"}
                """.formatted(note)).andExpect(jsonPath("$.code").value(200));
        bindings.upsertPoolRecordBinding("Role", "1", 1L, null, null, "寻访昵称");
        bindings.upsertBinding("Role", "1", 1L, "official", "官服", "玩家昵称");
        var accounts = service.listUserAccounts(1L);
        assertThat(accounts).hasSize(2).anySatisfy(item -> {
            assertThat(item.playerDataImported()).isTrue();
            assertThat(item.account().getServerId()).isEqualTo("1");
            assertThat(item.account().getServerName()).isEqualTo("官服");
            assertThat(item.account().getNickName()).isEqualTo("玩家昵称");
            assertThat(item.note()).isEqualTo(note);
        }).anySatisfy(item -> {
            assertThat(item.account().getServerId()).isEmpty();
            assertThat(item.playerDataImported()).isFalse();
            assertThat(item.note()).isEqualTo("寻访备注");
        });
        assertThat(bindings.selectPoolBinding("Role", "1", 1L).getNote()).isEqualTo(note);
    }

    @Test
    void playerThenPoolRefreshesOnlyProvidedFieldsOnTheSameBinding() throws Exception {
        bindings.upsertBinding("Role", "1", 1L, "official", "原服名", "原昵称");
        bindings.upsertBinding("Role", "2", 1L, "other", "其他服", "其他昵称");
        assertThat(bindings.selectPoolBinding("Role", "1", 1L)).isNull();
        bindings.upsertPoolRecordBinding("Role", "1", 1L, null, "官服", "新昵称");
        bindings.upsertPoolRecordBinding("Role", "1", 1L, null, null, null);
        var current = bindings.selectPoolBinding("Role", "1", 1L);
        assertThat(current.getPlayerDataImported()).isEqualTo(1);
        assertThat(current.getServerType()).isEqualTo("official");
        assertThat(current.getServerName()).isEqualTo("官服");
        assertThat(current.getNickName()).isEqualTo("新昵称");
        assertThat(current.getSource()).isEqualTo("skland");
        assertThat(bindings.selectPoolBinding("Role", "1", 2L)).isNull();
        assertThat(bindings.selectPoolBinding("Role", "2", 1L)).isNull();
        assertThat(bindings.selectByOwnerOrderByUpdateTime(1L)).hasSize(3);
        mvc.perform(get(LIST))
                .andExpect(jsonPath("$.data[?(@.serverId=='1')].playerDataImported", contains(true)))
                .andExpect(jsonPath("$.data[?(@.serverId=='')].playerDataImported", contains(false)));
    }

    @Test
    void unassignedPatReadAndListUseSnapshotOrderAndNeverSwitchGames() throws Exception {
        db.execute("CREATE TABLE ef_player_data (role_id VARCHAR(32), server_id VARCHAR(16), "
                + "player_data VARCHAR(255), update_time TIMESTAMP)");
        db.update("UPDATE ef_account_binding SET player_data_imported=1");
        db.update("INSERT INTO ef_player_data VALUES ('Role','','{}','2026-08-01 00:00:00'),"
                + "('Role','2','{}','2026-08-01 00:00:00'),('Pool','1','{}','2026-09-01 00:00:00')");
        bindings.upsertPoolRecordBinding("Pool", "1", 1L, null, null, null);
        String path = "/pat/ef-accounts";
        PatContext.set(new PatPrincipal(1L, "app", "gama-data.read", null, false, () -> true));
        mvc.perform(get(path)).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get(path + "/player-data")).andExpect(jsonPath("$.code").value(10002));
        bindings.upsertBinding("Role", "3", 1L, null, null, null);
        db.update("INSERT INTO ef_player_data VALUES ('Role','1','{}','2026-02-01 00:00:00'),"
                + "('Role','3','{}','2026-01-01 00:00:00')");
        mvc.perform(get(path)).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].serverId").value("1"));
        mvc.perform(get(path + "/player-data")).andExpect(jsonPath("$.data.serverId").value("1"));
        db.update("UPDATE ef_player_data SET update_time='2026-05-01 00:00:00' WHERE server_id='3'");
        mvc.perform(get(path)).andExpect(jsonPath("$.data[0].serverId").value("3"));
        mvc.perform(get(path + "/player-data")).andExpect(jsonPath("$.data.serverId").value("3"));
        mvc.perform(get(path + "/player-data").param("roleId", "Role").param("serverId", "1"))
                .andExpect(jsonPath("$.code").value(90020));
        var fixed = new com.orange.entity.dto.pat.PatPayload();
        fixed.setGameCode("Arknights:Endfield");
        fixed.setGameUid("Role");
        fixed.setServerId("1");
        PatContext.set(new PatPrincipal(1L, "app", "gama-data.read", fixed, true, () -> true));
        mvc.perform(get(path + "/player-data")).andExpect(jsonPath("$.data.serverId").value("1"));
        db.update("DELETE FROM ef_account_binding WHERE owner_uid=1 AND role_id='Role' AND server_id='1'");
        mvc.perform(get(path + "/player-data")).andExpect(jsonPath("$.code").value(90020));
    }

    @Test
    void poolOnlyCannotReadAnotherOwnersPlayerDataEvenAsLatest() {
        db.execute("CREATE TABLE ef_player_data (role_id VARCHAR(32), server_id VARCHAR(16), "
                + "player_data VARCHAR(255), update_time TIMESTAMP)");
        db.update("INSERT INTO ef_player_data VALUES ('Shared', '1', '{}', CURRENT_TIMESTAMP)");
        bindings.upsertBinding("Shared", "1", 2L, null, null, null);
        bindings.upsertPoolRecordBinding("Shared", "1", 1L, "official", "官服", "昵称");
        assertThat(bindings.countBinding("Shared", "1", 1L)).isZero();
        assertThat(players.selectLatestByOwner(1L)).isNull();
        assertThat(players.selectLatestByOwner(2L).getRoleId()).isEqualTo("Shared");
        assertThat(bindings.selectPoolBinding("Shared", "1", 2L)).isNull();
        bindings.upsertBinding("Shared", "1", 1L, null, null, null);
        assertThat(bindings.countBinding("Shared", "1", 1L)).isOne();
        assertThat(players.selectLatestByOwner(1L).getRoleId()).isEqualTo("Shared");
        assertThat(bindings.selectPoolBinding("Shared", "1", 1L).getServerName()).isEqualTo("官服");
    }

    @Test
    void poolReadsOnlyServerOneAndFillsMissingServerMetadata() {
        db.update("UPDATE ef_account_binding SET pool_record_imported=1, nick_name='旧' WHERE server_id=''");
        var pools = new EfPoolRecordTaskService(null, bindings, null, null, null, null);
        assertThat(bindings.selectPoolBinding("Role", "1", 1L)).isNull();
        assertThat(pools.listImportedAccounts(1L)).isEmpty();
        bindings.upsertPoolRecordBinding("Role", "1", 1L, null, null, "新");
        bindings.upsertPoolRecordBinding("Fresh", "1", 2L, null, null, null);
        for (var binding : List.of(bindings.selectPoolBinding("Role", "1", 1L),
                bindings.selectPoolBinding("Fresh", "1", 2L))) {
            assertThat(binding.getServerType()).isEqualTo("domestic");
            assertThat(binding.getServerName()).isEqualTo("China");
            assertThat(binding.getSource()).isEqualTo("skland");
        }
        db.update("UPDATE ef_account_binding SET pool_record_imported=1 WHERE server_id='2'");
        assertThat(bindings.selectPoolBinding("Role", "1", 1L).getNickName()).isEqualTo("新");
        assertThat(pools.listImportedAccounts(1L)).singleElement()
                .satisfies(account -> assertThat(account.getNickName()).isEqualTo("新"));
        assertThat(bindings.selectPoolBinding("Role", "1", 2L)).isNull();
        assertThat(pools.listImportedAccounts(2L)).singleElement()
                .satisfies(account -> assertThat(account.getRoleId()).isEqualTo("Fresh"));
    }

    @Test
    void rejectsInvalidAndUnboundTargetsWithoutCreatingBindings() throws Exception {
        for (String body : List.of("""
                {"roleId":"Role","note":"x"}
                """, """
                {"roleId":"Role","serverId":"1"}
                """, """
                {"roleId":"","serverId":"1","note":"x"}
                """, """
                {"roleId":"Role","serverId":" ","note":"x"}
                """, """
                {"roleId":"Role","serverId":"1","note":null}
                """, """
                {"roleId":"Role","serverId":"1","note":"%s"}
                """.formatted("备".repeat(256)))) {
            update(body).andExpect(jsonPath("$.code").value(10002));
        }
        for (String body : List.of("""
                {"roleId":"Role","serverId":"2","note":"x","uid":2}
                """, """
                {"roleId":"role","serverId":"1","note":"x"}
                """)) {
            update(body).andExpect(jsonPath("$.code").value(80008));
        }
        assertThat(db.queryForObject("SELECT COUNT(*) FROM ef_account_binding", Integer.class)).isEqualTo(4);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM ef_account_binding WHERE note='x'", Integer.class)).isZero();
    }

    @TestConfiguration
    @EnableTransactionManagement
    static class Config {
        @Bean DataSource source() {
            return new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        }

        @Bean PlatformTransactionManager transactions(DataSource source) {
            return new DataSourceTransactionManager(source);
        }

        @Bean SqlSessionTemplate session(DataSource source) throws Exception {
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            var session = new SqlSessionTemplate(factory.getObject());
            session.getConfiguration().addMapper(EfAccountBindingMapper.class);
            session.getConfiguration().addMapper(EfPlayerDataMapper.class);
            session.getConfiguration().addMapper(EfProfileDeletionMapper.class);
            session.getConfiguration().addMapper(TlcPatMapper.class);
            return session;
        }

        @Bean EfAccountBindingMapper bindings(SqlSessionTemplate session) {
            return session.getMapper(EfAccountBindingMapper.class);
        }

        @Bean EfPlayerDataMapper players(SqlSessionTemplate session) {
            return session.getMapper(EfPlayerDataMapper.class);
        }

        @Bean EfPlayerDataService service(EfAccountBindingMapper bindings, EfPlayerDataMapper players,
                                          SqlSessionTemplate session) {
            return new EfPlayerDataServiceImpl(bindings, players,
                    new ObjectMapper(), mock(StringRedisTemplate.class), session.getMapper(EfProfileDeletionMapper.class),
                    new PatServiceImpl(session.getMapper(TlcPatMapper.class), null, new ObjectMapper(),
                org.mockito.Mockito.mock(com.orange.service.impl.PatProfileVerifier.class)));
        }
    }
}
