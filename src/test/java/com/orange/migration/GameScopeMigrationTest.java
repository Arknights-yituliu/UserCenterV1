package com.orange.migration;

import com.orange.common.util.OAuthScopeMigrationUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GameScopeMigrationTest {
    private final DriverManagerDataSource source = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
    private final JdbcTemplate db = new JdbcTemplate(source);

    @Test
    void schemaCheckAcceptsOnlyNullableUnsignedFavorWithZeroDefault() {
        assertThat(GameScopeMigrationCli.validFavorColumn("tinyint unsigned", "YES", "0")).isTrue();
        assertThat(GameScopeMigrationCli.validFavorColumn("tinyint(3) unsigned", "YES", "0")).isTrue();
        assertThat(GameScopeMigrationCli.validFavorColumn("tinyint", "YES", "0")).isFalse();
        assertThat(GameScopeMigrationCli.validFavorColumn("tinyint unsigned", "NO", "0")).isFalse();
        assertThat(GameScopeMigrationCli.validFavorColumn("tinyint unsigned", "YES", null)).isFalse();
    }

    @BeforeEach
    void prepare() {
        db.execute("CREATE TABLE oauth_client(id VARCHAR PRIMARY KEY, auth_methods VARCHAR, scopes VARCHAR)");
        db.execute("CREATE TABLE oauth_user_scope(id BIGINT PRIMARY KEY, client_id VARCHAR, scopes VARCHAR)");
        db.execute("CREATE TABLE tlc_pat(id BIGINT PRIMARY KEY, uid BIGINT, client_id VARCHAR, scope VARCHAR,"
                + " payload VARCHAR, expire_time TIMESTAMP)");
        db.update("INSERT INTO oauth_client VALUES ('app','client_secret_post','all,arknights-data.read')");
        db.update("INSERT INTO oauth_user_scope VALUES (1,'app','user.read,endfield-data.write')");
    }

    @Test
    void devPreviewLoadsProfileSectionWithoutSeparateDevFile(@TempDir Path resources) throws IOException {
        Files.writeString(resources.resolve("application.properties"), """
                spring.config.activate.on-profile=dev
                spring.datasource.url=jdbc:h2:mem:profileSection
                """);
        var env = new MockEnvironment().withProperty("spring.profiles.active", "dev");
        var dataSource = GameScopeMigrationDevIT.devDataSource(env, resources);
        assertThat(dataSource.getUrl()).isEqualTo("jdbc:h2:mem:profileSection");
    }

    @Test
    void devPreviewRejectsMissingUrlAndNonDevProfiles(@TempDir Path resources) throws IOException {
        Files.writeString(resources.resolve("application.properties"), "spring.application.name=preview");
        var missing = new MockEnvironment().withProperty("spring.profiles.active", "dev");
        assertThatThrownBy(() -> GameScopeMigrationDevIT.devDataSource(missing, resources))
                .isInstanceOf(AssertionError.class).hasMessageContaining("spring.datasource.url");
        var other = new MockEnvironment().withProperty("spring.profiles.active", "test")
                .withProperty("spring.datasource.url", "jdbc:h2:mem:other");
        assertThatThrownBy(() -> GameScopeMigrationDevIT.devDataSource(other, resources))
                .isInstanceOf(AssertionError.class).hasMessageContaining("仅允许 dev");
    }

    @Test
    void conversionIsOrderedAndIdempotent() {
        var result = OAuthScopeMigrationUtil.convert(" arknights-data.read ,user.read,,endfield-data.read,"
                + "gama-data.read,endfield-data.write,arknights-data.write,other,");
        assertThat(result.convertedScope()).isEqualTo("gama-data.read,user.read,gama-data.write,other");
        assertThat(result.duplicateScopesRemoved()).containsExactly("gama-data.read", "gama-data.read", "gama-data.write");
        assertThat(result.blankSegmentsRemoved()).isEqualTo(2);
        assertThat(result.replacedScopes()).hasSize(4);
        assertThat(OAuthScopeMigrationUtil.convert(result.convertedScope()).changed()).isFalse();
        assertThat(OAuthScopeMigrationUtil.convert(null).isEmptyAfterConversion()).isTrue();
        assertThat(OAuthScopeMigrationUtil.convert(" , ").isEmptyAfterConversion()).isTrue();
        assertThat(OAuthScopeMigrationUtil.convert("Arknights-data.read,endfield-data.read.extra").changed()).isFalse();
    }

    private void pat(long id, String scope, String payload) {
        db.update("INSERT INTO tlc_pat VALUES (?,1,'app',?,?,DATEADD('DAY',1,CURRENT_TIMESTAMP))",
                id, scope, payload);
    }

    private String payload(long id) {
        return db.queryForObject("SELECT payload FROM tlc_pat WHERE id=?", String.class, id);
    }

    private String clientScope() {
        return db.queryForObject("SELECT scopes FROM oauth_client", String.class);
    }

    @Test
    void preservesPayloadAndOnlyTagsOriginalSingleGamePresets() {
        String raw = "{\"game_uid\":\"same\",\"extra\":{\"v\":22}}";
        pat(1, "arknights-data.read", raw);
        pat(2, "endfield-data.read", raw);
        pat(3, "endfield-data.read,arknights-data.read", raw);
        pat(4, "gama-data.read", raw);
        pat(5, "endfield-data.write", null);
        pat(6, "endfield-data.read", "{\"gameUid\":\"same\"}");
        db.update("UPDATE tlc_pat SET expire_time=TIMESTAMP '2000-01-01 00:00:00' WHERE id=6");
        var preview = GameScopeMigration.run(source, false);
        assertThat(preview.errors()).isZero();
        assertThat(preview.changes()).isEqualTo(7);
        assertThat(payload(1)).isEqualTo(raw);
        assertThat(clientScope()).isEqualTo("all,arknights-data.read");
        assertThat(GameScopeMigration.run(source, true)).isEqualTo(preview);
        assertThat(clientScope()).isEqualTo("all,gama-data.read");
        assertThat(db.queryForObject("SELECT scopes FROM oauth_user_scope", String.class))
                .isEqualTo("user.read,gama-data.write");
        assertThat(payload(1)).contains("\"game_code\":\"Arknights\"", "\"extra\":{\"v\":22}");
        assertThat(payload(2)).contains("Arknights:Endfield");
        assertThat(payload(3)).isEqualTo(raw);
        assertThat(payload(4)).isEqualTo(raw);
        assertThat(payload(5)).isNull();
        assertThat(payload(6)).contains("Arknights:Endfield");
        assertThat(GameScopeMigration.run(source, true).changes()).isZero();
    }

    @Test
    void previewLocatesUnknownScopesAndEveryDuplicateWithoutPrintingPrivateData() {
        String raw = "{\"game_uid\":\"private-role\",\"extra\":\"private-data\"}";
        pat(12, "endfield-data.read", raw);
        pat(10, "endfield-data.read", raw);
        pat(11, "endfield-data.read", raw);
        pat(13, "user.read,old-game.read", null);
        pat(14, "endfield-data.read endfield-data.write", null);
        pat(15, "tlc_pat_" + "a".repeat(64), null);
        db.update("UPDATE tlc_pat SET expire_time=TIMESTAMP '2000-01-01 00:00:00' WHERE id=15");

        var details = new ArrayList<String>();
        var report = GameScopeMigration.preview(source, details::add);

        assertThat(report.errors()).isEqualTo(3);
        assertThat(report.counts()).containsEntry("pat.active", 5).containsEntry("pat.expired", 1)
                .containsEntry("pat.unknown", 3).containsEntry("pat.existingDuplicate", 2)
                .containsEntry("pat.duplicateGroups", 1);
        assertThat(details).hasSize(5);
        assertThat(details.get(0)).contains("tlc_pat.id=11", "firstId=10", "Arknights:Endfield", "gama-data.read");
        assertThat(details.get(1)).contains("tlc_pat.id=12", "firstId=10");
        assertThat(details.get(2)).contains("tlc_pat.id=13", "unknown=[old-game.read]");
        assertThat(details.get(3)).contains("tlc_pat.id=14", "<check-separator>");
        assertThat(details.get(4)).contains("tlc_pat.id=15", "active=false", "<redacted>");
        assertThat(details.toString()).doesNotContain("private-role", "private-data", "tlc_pat_", "uid=", "clientId=");
        assertThat(report.toString()).doesNotContain("old-game.read", "tlc_pat.id");
        assertThat(payload(10)).isEqualTo(raw);
        assertThat(GameScopeMigration.run(source, true)).isEqualTo(report);
        assertThat(clientScope()).isEqualTo("all,arknights-data.read");
    }

    @Test
    void earlyNamesAndPreexistingDuplicatesMigrateWithoutRemovingAnyPat() {
        String ak = "{\"game_uid\":\"a\",\"source\":\"skland\",\"extra\":1}";
        String ef = "{\"game_uid\":\"b\",\"server_id\":\"1\"}";
        pat(1, "ak-data.write", ak);
        pat(2, "ak-data.read", ak);
        pat(3, "ef-data.read", ef);
        pat(4, "ef-data.write", ef);
        pat(5, "arknights-data.read", ak);
        pat(6, "endfield-data.read", ef);
        var details = new ArrayList<String>();
        var preview = GameScopeMigration.preview(source, details::add);
        assertThat(preview.errors()).isZero();
        assertThat(preview.changes()).isEqualTo(8);
        assertThat(preview.counts()).containsEntry("pat.gameCodeAdded", 6)
                .containsEntry("pat.existingDuplicate", 2).containsEntry("pat.duplicateGroups", 2)
                .doesNotContainKeys("pat.unknown", "pat.duplicatePreset");
        assertThat(details).hasSize(2).allMatch(line -> line.startsWith("[dev warning]"));
        assertThat(GameScopeMigration.run(source, true)).isEqualTo(preview);
        assertThat(db.queryForList("SELECT scope FROM tlc_pat ORDER BY id", String.class))
                .containsExactly("gama-data.write", "gama-data.read", "gama-data.read",
                        "gama-data.write", "gama-data.read", "gama-data.read");
        assertThat(payload(1)).contains("\"game_code\":\"Arknights\"", "\"extra\":1");
        assertThat(payload(2)).isEqualTo(payload(5));
        assertThat(payload(3)).contains("\"game_code\":\"Arknights:Endfield\"");
        assertThat(payload(4)).isEqualTo(payload(6));
        var verify = GameScopeMigration.run(source, true);
        assertThat(verify.errors()).isZero();
        assertThat(verify.changes()).isZero();
        assertThat(verify.counts()).containsEntry("pat.existingDuplicate", 2);
    }

    @Test
    void aliasesAreExactAndOnlyMigrationWidensThem() {
        var result = OAuthScopeMigrationUtil.convert("ak-data.read,arknights-data.read,ef-data.write,AK-data.write,ef-data.read.x");
        assertThat(result.convertedScope()).isEqualTo("gama-data.read,gama-data.write,AK-data.write,ef-data.read.x");
        assertThat(result.replacedScopes()).containsExactly("ak-data.read", "arknights-data.read", "ef-data.write");
        assertThat(OAuthScopeMigrationUtil.convert(result.convertedScope()).changed()).isFalse();
    }

    @Test
    void migrationCreatedConflictStillBlocksEvenWithoutOtherErrors() {
        pat(1, "ak-data.read", "{\"game_uid\":\"same\"}");
        pat(2, "gama-data.read", "{\"game_uid\":\"same\",\"game_code\":\"Arknights\"}");
        var report = GameScopeMigration.run(source, true);
        assertThat(report.errors()).isOne();
        assertThat(report.counts()).containsEntry("pat.duplicatePreset", 1).doesNotContainKey("pat.existingDuplicate");
        assertThat(clientScope()).isEqualTo("all,arknights-data.read");
        assertThat(payload(1)).doesNotContain("game_code");
    }

    @Test
    void anyConflictBlocksAllDatabaseChanges() {
        pat(1, "arknights-data.read", "{\"game_uid\":\"same\"}");
        pat(2, "gama-data.read", "{\"game_uid\":\"same\",\"game_code\":\"Arknights\"}");
        pat(3, "endfield-data.read", "{\"game_code\":\"Arknights\"}");
        pat(4, "endfield-data.read", "bad");
        pat(5, "unknown", null);
        pat(6, ", ,", null);
        db.update("UPDATE oauth_client SET auth_methods='none'");
        var report = GameScopeMigration.run(source, true);
        assertThat(report.errors()).isEqualTo(6);
        assertThat(report.counts()).containsEntry("pat.duplicatePreset", 1).containsEntry("client.illegalAll", 1);
        assertThat(clientScope()).isEqualTo("all,arknights-data.read");
    }

    @Test
    void databaseFailureRollsBackEarlierUpdates() {
        db.execute("ALTER TABLE oauth_user_scope ADD CONSTRAINT fail_update CHECK (scopes NOT LIKE '%gama-data%')");
        assertThatThrownBy(() -> GameScopeMigration.run(source, true))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(clientScope()).isEqualTo("all,arknights-data.read");
    }
}
