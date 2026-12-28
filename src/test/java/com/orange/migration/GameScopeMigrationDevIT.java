package com.orange.migration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** 显式指定 dev 后才运行。仅加载 Spring 配置并预演三张表，不启动应用或执行回写。 */
@EnabledIfSystemProperty(named = "spring.profiles.active", matches = "dev")
class GameScopeMigrationDevIT {
    static DriverManagerDataSource devDataSource(ConfigurableEnvironment env, Path resources) {
        // IDEA 可能尚未将配置复制到测试类路径。显式 spring.config.location 仍优先。
        if (Files.isDirectory(resources) && !env.containsProperty("spring.config.location")) {
            env.getPropertySources().addLast(new MapPropertySource("devPreviewDefaults",
                    Map.of("spring.config.location", resources.toUri().toString())));
        }
        ConfigDataEnvironmentPostProcessor.applyTo(env);
        assertArrayEquals(new String[]{"dev"}, env.getActiveProfiles(), "仅允许 dev 环境");

        // dev 可以由独立配置文件或主配置中的 profile 区段提供，校验生效值即可。
        String url = env.getProperty("spring.datasource.url");
        assertTrue(url != null && url.startsWith("jdbc:"),
                "dev 未解析到有效的 spring.datasource.url，请检查运行目录、spring.config.location 和数据源环境变量");
        return new DriverManagerDataSource(url, env.getProperty("spring.datasource.username"),
                env.getProperty("spring.datasource.password"));
    }

    @Test
    void previewGameScopes() {
        var source = devDataSource(new StandardEnvironment(), Path.of("src/main/resources"));
        GameScopeMigration.Report report;
        try {
            report = GameScopeMigration.preview(source, System.out::println);
        } catch (RuntimeException ex) {
            // 仅报告错误类别和 SQL 状态，不暴露 JDBC 地址、账号及查询数据。
            Throwable cause = ex;
            while (cause.getCause() != null && !(cause instanceof SQLException)) {
                cause = cause.getCause();
            }
            String detail = cause instanceof SQLException sql
                    ? "SQLState=" + sql.getSQLState() + ", errorCode=" + sql.getErrorCode()
                    : cause.getClass().getSimpleName();
            fail("dev 预演失败，请检查数据库连接、表结构及查询权限 (" + detail + ")");
            return;
        }

        System.out.printf("[dev dry-run] changes=%d errors=%d warnings=%d%n", report.changes(), report.errors(),
                report.counts().getOrDefault("pat.existingDuplicate", 0));
        new TreeMap<>(report.counts()).forEach((key, count) -> System.out.printf("  %s=%d%n", key, count));
        assertEquals(0, report.errors(), "预演发现异常，请检查 [dev issue] 明细和分类统计。未执行回写");
    }
}
