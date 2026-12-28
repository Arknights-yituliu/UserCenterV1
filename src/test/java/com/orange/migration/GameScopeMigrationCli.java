package com.orange.migration;

import com.orange.migration.GameScopeMigration.Report;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.orange.migration.GameScopeMigration.run;

/** 独立维护工具，不加载应用配置。仅在停写窗口执行 --apply。 */
public final class GameScopeMigrationCli {
    public static void main(String[] args) {
        boolean checkSchema = Arrays.equals(args, new String[]{"--check-schema"});
        boolean apply = Arrays.equals(args, new String[]{"--apply"});
        if (args.length != 0 && !checkSchema && !apply && !Arrays.equals(args, new String[]{"--dry-run"})) {
            throw new IllegalArgumentException("Expected --dry-run (default), --check-schema or --apply");
        }
        try {
            var db = new DriverManagerDataSource(env("TCL_MIGRATION_JDBC_URL"),
                    env("TCL_MIGRATION_DB_USER"), env("TCL_MIGRATION_DB_PASSWORD"));
            if (checkSchema) {
                List<String> issues = checkSchema(new JdbcTemplate(db));
                System.out.println("schema issues=" + issues);
                if (!issues.isEmpty()) throw new IllegalStateException("Incomplete schema");
                return;
            }
            Report report = run(db, apply);
            System.out.println((apply ? "preflight " : "dry-run ") + report);
            if (report.errors() != 0) {
                throw new IllegalStateException("Preflight blocked");
            }
            if (apply) {
                Report remaining = run(db, false);
                System.out.println("verify " + remaining);
                if (remaining.errors() != 0 || remaining.changes() != 0) {
                    throw new IllegalStateException("Verification failed");
                }
            }
        } catch (Exception e) {
            // 驱动异常可能带连接信息或 SQL 参数，禁止输出异常消息和堆栈。
            System.err.println("Migration stopped: " + e.getClass().getSimpleName()
                    + ". Check configuration, keep writes paused and repeat dry-run.");
            System.exit(1);
        }
    }

    /** 只检查当前 MySQL 库的元数据，不读取业务数据或修改结构。 */
    static List<String> checkSchema(JdbcTemplate db) {
        var required = Map.of(
                "ak_operator_state", List.of("favor_percent"),
                "ak_operator_state_custom", List.of("favor_percent"),
                "ef_account_binding", List.of("owner_uid", "role_id", "server_id"),
                "ef_gacha_income", List.of("role_id", "seq_id", "resource_type", "event_time", "amount", "source"),
                "ef_gacha_income_task", List.of("task_id", "owner_uid", "role_id", "state", "pages", "inserted",
                        "started", "finished", "failure_reason", "error_response"));
        List<String> issues = new ArrayList<>();
        required.forEach((table, fields) -> {
            Set<String> missing = new HashSet<>(fields);
            db.query("""
                    SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT
                    FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?
                    """, (RowCallbackHandler) row -> {
                String column = row.getString("COLUMN_NAME");
                missing.remove(column);
                if (column.equals("favor_percent") && !validFavorColumn(row.getString("COLUMN_TYPE"),
                        row.getString("IS_NULLABLE"), row.getString("COLUMN_DEFAULT"))) {
                    issues.add(table + ".favor_percent (definition)");
                }
            }, table);
            missing.forEach(field -> issues.add(table + "." + field + " (missing)"));
        });
        return issues;
    }

    static boolean validFavorColumn(String type, String nullable, String defaultValue) {
        return type.matches("(?i)tinyint([(][0-9]+[)])? unsigned") && "YES".equals(nullable)
                && "0".equals(defaultValue);
    }

    private static String env(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            System.err.println("Missing " + name);
            throw new IllegalArgumentException();
        }
        return value;
    }
}
