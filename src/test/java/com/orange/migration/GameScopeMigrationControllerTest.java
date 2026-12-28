package com.orange.migration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class GameScopeMigrationControllerTest {
    private static final String PATH = "/internal/migration/game-scopes";
    private final DataSource source = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
    private final JdbcTemplate db = new JdbcTemplate(source);
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withBean(DataSource.class, () -> source)
            .withUserConfiguration(GameScopeMigrationController.class);

    @Test
    void registersWithoutConfigurationAndWaitsForPost() {
        prepare();
        context.run(ctx -> {
            assertThat(ctx).hasSingleBean(GameScopeMigrationController.class);
            assertThat(db.queryForObject("SELECT scopes FROM oauth_client", String.class)).isEqualTo("ak-data.read");
            assertThat(db.queryForObject("SELECT scopes FROM oauth_user_scope", String.class)).isEqualTo("ef-data.write");
            assertThat(db.queryForObject("SELECT scope FROM tlc_pat", String.class)).isEqualTo("ak-data.read");
        });
    }

    private void prepare() {
        db.execute("CREATE TABLE oauth_client(id VARCHAR PRIMARY KEY, auth_methods VARCHAR, scopes VARCHAR)");
        db.execute("CREATE TABLE oauth_user_scope(id BIGINT PRIMARY KEY, client_id VARCHAR, scopes VARCHAR)");
        db.execute("CREATE TABLE tlc_pat(id BIGINT PRIMARY KEY, uid BIGINT, client_id VARCHAR, scope VARCHAR,"
                + " payload VARCHAR, expire_time TIMESTAMP)");
        db.update("INSERT INTO oauth_client VALUES ('app','none','ak-data.read')");
        db.update("INSERT INTO oauth_user_scope VALUES (1,'app','ef-data.write')");
        db.update("INSERT INTO tlc_pat VALUES (1,1,'app','ak-data.read',?,DATEADD('DAY',1,CURRENT_TIMESTAMP))",
                "{\"game_uid\":\"private-role\"}");
    }

    @Test
    void emptyPostAppliesOnceAndReturnsOnlyCounts() {
        prepare();
        context.run(ctx -> {
            MockMvc mvc = MockMvcBuilders.standaloneSetup(ctx.getBean(GameScopeMigrationController.class)).build();
            mvc.perform(get(PATH)).andExpect(status().isMethodNotAllowed());
            mvc.perform(post(PATH)).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.errors").value(0)).andExpect(jsonPath("$.data.changes").value(3))
                    .andExpect(content().string(not(containsString("private-role"))));
            assertThat(db.queryForObject("SELECT scopes FROM oauth_client", String.class)).isEqualTo("gama-data.read");
            assertThat(db.queryForObject("SELECT scopes FROM oauth_user_scope", String.class)).isEqualTo("gama-data.write");
            assertThat(db.queryForObject("SELECT payload FROM tlc_pat", String.class)).contains("Arknights");
            mvc.perform(post(PATH)).andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.changes").value(0));
        });
    }

    @Test
    void invalidDataAndFailedUpdateDoNotCommitOtherTables() throws Exception {
        prepare();
        var mvc = MockMvcBuilders.standaloneSetup(new GameScopeMigrationController(source)).build();
        db.update("UPDATE tlc_pat SET payload='bad'");
        mvc.perform(post(PATH)).andExpect(jsonPath("$.code").value(10002))
                .andExpect(jsonPath("$.data.errors").value(1));
        assertThat(db.queryForObject("SELECT scopes FROM oauth_client", String.class)).isEqualTo("ak-data.read");
        db.update("UPDATE tlc_pat SET payload=NULL");
        db.execute("ALTER TABLE tlc_pat ADD CONSTRAINT block_write CHECK (scope='ak-data.read')");
        mvc.perform(post(PATH)).andExpect(jsonPath("$.code").value(40001))
                .andExpect(content().string(not(containsString("block_write"))));
        assertThat(db.queryForObject("SELECT scopes FROM oauth_client", String.class)).isEqualTo("ak-data.read");
        assertThat(db.queryForObject("SELECT scopes FROM oauth_user_scope", String.class)).isEqualTo("ef-data.write");
    }
}
