package com.orange.service.impl;

import com.orange.common.context.UserContext;
import com.orange.common.exception.AkAccountExceptionHandler;
import com.orange.controller.user.EfPlayerDataController;
import com.orange.service.EfPlayerDataService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitConfig(EfAccountNoteDatabaseTest.Config.class)
@DirtiesContext
class EfProfileDeletionDatabaseTest {
    private static final String URL = "/user/ef-accounts/profiles";
    private static final List<String> SHARED = List.of("ef_player_data", "ef_character_pool_record", "ef_weapon_pool_record");
    @Autowired private DataSource source;
    @Autowired private EfPlayerDataService service;
    private JdbcTemplate db;
    private MockMvc mvc;

    @BeforeEach
    void prepare() throws Exception {
        db = new JdbcTemplate(source);
        db.execute("SET MODE MySQL");
        for (String table : List.of("ef_account_binding", "ef_player_pool_record_task", "ef_player_data",
                "ef_character_pool_record", "ef_weapon_pool_record", "user_info", "tlc_pat")) {
            db.execute("DROP TABLE IF EXISTS " + table);
        }
        String schema = Files.readString(Path.of("src/main/resources/db/schema-ef.sql"));
        for (String table : List.of("ef_account_binding", "ef_player_pool_record_task")) {
            int start = schema.indexOf("CREATE TABLE IF NOT EXISTS `" + table + "`");
            db.execute(schema.substring(start, schema.indexOf(") ENGINE", start) + 1)
                    .replaceAll(" COMMENT '[^']*'", ""));
        }
        db.execute("CREATE TABLE user_info (uid BIGINT PRIMARY KEY)");
        db.update("INSERT INTO user_info VALUES (1), (2)");
        db.update("INSERT INTO ef_account_binding (owner_uid,role_id,server_id,note) VALUES "
                + "(1,'R','1','mine'),(2,'R','1','other'),(1,'R','','empty')");
        for (String table : SHARED) {
            db.execute("CREATE TABLE " + table + " (role_id VARCHAR(32), server_id VARCHAR(16))");
            db.update("INSERT INTO " + table + " VALUES ('R','1'),('R',''),('r','1')");
        }
        db.update("INSERT INTO ef_player_pool_record_task (task_id,owner_uid,role_id,complete_flag,start_flag) "
                + "VALUES ('mine',1,'R',1,1),('other',2,'R',1,1),('different',1,'r',1,1)");
        db.execute("CREATE TABLE tlc_pat (id BIGINT PRIMARY KEY, uid BIGINT, scope VARCHAR(128), payload VARCHAR(512))");
        db.update("""
                INSERT INTO tlc_pat VALUES
                (1,1,'endfield-data.read','{"game_uid":"R","server_id":"1"}'),
                (2,1,'endfield-data.write','{"gameUid":" R ","serverId":" 1 "}'),
                (3,1,'endfield-data.read','{"game_uid":"R"}'),
                (4,1,'endfield-data.read','{"game_uid":"r","server_id":"1"}'),
                (5,1,'endfield-data.read endfield-data.write','{"game_uid":"R","server_id":"1"}'),
                (6,1,'all','{"game_uid":"R","server_id":"1"}'),
                (7,1,'gama-data.write','{"game_uid":"R","server_id":"1"}'),
                (8,2,'endfield-data.write','{"game_uid":"R","server_id":"1"}'),
                (9,1,'endfield-data.write',NULL)
                """);
        mvc = MockMvcBuilders.standaloneSetup(new EfPlayerDataController(service))
                .setControllerAdvice(new AkAccountExceptionHandler()).build();
        UserContext.set(1L, null, null);
    }

    @AfterEach void clear() {
        UserContext.clear();
    }

    private void remove(String server, int code) throws Exception {
        mvc.perform(delete(URL).param("roleId", "R").param("serverId", server).param("uid", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(code));
    }

    private List<Long> tokens() {
        return db.queryForList("SELECT id FROM tlc_pat ORDER BY id", Long.class);
    }

    private void assertShared(int remaining) {
        for (String table : SHARED) {
            assertThat(db.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE role_id='R' AND server_id='1'",
                    Integer.class)).as(table).isEqualTo(remaining);
        }
    }

    @Test void retainsSharedDataUntilLastOwnerAndRevokesOnlyMatchingPresets() throws Exception {
        db.update("INSERT INTO ef_player_pool_record_task(task_id,owner_uid,start_flag) VALUES ('pending',1,0),('active',1,1)");
        remove("1", 200);
        assertShared(1);
        assertThat(tokens()).containsExactly(3L, 4L, 5L, 6L, 7L, 8L, 9L);
        assertThat(db.queryForList("SELECT note FROM ef_account_binding", String.class))
                .containsExactlyInAnyOrder("other", "empty");
        assertThat(db.queryForList("SELECT task_id FROM ef_player_pool_record_task", String.class))
                .containsExactlyInAnyOrder("other", "different", "pending", "active");
        remove("1", 80008);
        UserContext.set(2L, null, null);
        remove("1", 200);
        assertShared(0);
        assertThat(tokens()).doesNotContain(8L);
        for (String table : SHARED) {
            assertThat(db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isEqualTo(2);
        }
        assertThat(db.queryForList("SELECT task_id FROM ef_player_pool_record_task", String.class))
                .containsExactlyInAnyOrder("different", "pending", "active");
    }

    @Test void requiresExplicitServerAndNeverClearsPoolRecordsForEmptyServer() throws Exception {
        mvc.perform(delete(URL).param("roleId", "R")).andExpect(jsonPath("$.code").value(10002));
        remove(" ", 10002);
        remove("2", 80008);
        remove("", 200);
        assertShared(1);
        assertThat(tokens()).hasSize(8).doesNotContain(3L);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM ef_player_data", Integer.class)).isEqualTo(2);
        for (String table : List.of("ef_character_pool_record", "ef_weapon_pool_record", "ef_player_pool_record_task")) {
            assertThat(db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isEqualTo(3);
        }
    }

    @Test void rollsBackBindingTasksTokensAndSharedDataOnLateFailure() throws Exception {
        db.update("DELETE FROM ef_account_binding WHERE owner_uid=2");
        db.execute("DROP TABLE ef_weapon_pool_record");
        remove("1", 40001);
        assertThat(tokens()).hasSize(9);
        for (String table : List.of("ef_account_binding", "ef_player_data", "ef_character_pool_record",
                "ef_player_pool_record_task")) {
            assertThat(db.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE role_id='R'", Integer.class))
                    .as(table).isEqualTo(2);
        }
    }
}
