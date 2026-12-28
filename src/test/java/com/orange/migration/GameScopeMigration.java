package com.orange.migration;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.orange.common.enums.OAuthClientAuthMethod;
import com.orange.common.enums.OAuthScope;
import com.orange.common.util.OAuthScopeMigrationUtil;
import com.orange.common.util.PatGameTarget;
import com.orange.entity.dto.pat.PatPayload;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/** 独立维护工具，不加载 Spring Boot 配置，不随服务启动。仅在停写窗口执行 --apply。 */
public final class GameScopeMigration {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    private final Set<String> affectedClients = new HashSet<>();
    private final Map<Slot, ExistingPat> activeSlots = new HashMap<>();
    private final Set<Slot> duplicateSlots = new HashSet<>();
    private final Consumer<String> diagnostic;
    private final List<Runnable> updates = new ArrayList<>();
    private final Map<String, Integer> counts = new LinkedHashMap<>();
    private int errors;

    private GameScopeMigration(Consumer<String> diagnostic) {
        this.diagnostic = diagnostic;
    }

    private record PatRow(long id, boolean active) {}
    private record ExistingPat(long id, String originalScope) {}
    private record Slot(long uid, String clientId, String scope, PatGameTarget target) {}
    record Report(Map<String, Integer> counts, int errors, int changes) {}

    public static void main(String[] args) {
        boolean apply = Arrays.equals(args, new String[]{"--apply"});
        if (args.length != 0 && !apply && !Arrays.equals(args, new String[]{"--dry-run"})) {
            throw new IllegalArgumentException("Expected --dry-run (default) or --apply");
        }
        try {
            var db = new DriverManagerDataSource(env("TCL_MIGRATION_JDBC_URL"),
                    env("TCL_MIGRATION_DB_USER"), env("TCL_MIGRATION_DB_PASSWORD"));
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

    private static String env(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            System.err.println("Missing " + name);
            throw new IllegalArgumentException();
        }
        return value;
    }

    static Report run(DataSource source, boolean apply) {
        return new GameScopeMigration(ignored -> {}).execute(source, apply);
    }

    /** 仅本地只读预演返回定位信息。正式工具的报告继续只包含汇总。 */
    static Report preview(DataSource source, Consumer<String> diagnostic) {
        return new GameScopeMigration(diagnostic).execute(source, false);
    }

    private Report execute(DataSource source, boolean apply) {
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        transaction.setReadOnly(!apply);
        transaction.executeWithoutResult(status -> {
            scanDatabase(new JdbcTemplate(source), apply ? " FOR UPDATE" : "");
            if (apply && errors == 0) {
                updates.forEach(Runnable::run);
            }
        });
        counts.put("affectedClients", affectedClients.size());
        return new Report(Map.copyOf(counts), errors, updates.size());
    }

    private void scanDatabase(JdbcTemplate db, String lock) {
        db.query("SELECT id, auth_methods, scopes FROM oauth_client" + lock, (RowCallbackHandler) row -> {
            String id = row.getString("id");
            boolean confidential = OAuthClientAuthMethod.CLIENT_SECRET_POST.matches(row.getString("auth_methods"));
            String original = row.getString("scopes");
            String scope = convert("client", original, id, confidential, null);
            if (scope != null && !scope.equals(original)) {
                update(db, "UPDATE oauth_client SET scopes=? WHERE id=?", scope, id);
            }
        });
        db.query("SELECT id, client_id, scopes FROM oauth_user_scope" + lock, (RowCallbackHandler) row -> {
            String original = row.getString("scopes");
            String scope = convert("custom", original, row.getString("client_id"), false, null);
            if (scope != null && !scope.equals(original)) {
                update(db, "UPDATE oauth_user_scope SET scopes=? WHERE id=?", scope, row.getLong("id"));
            }
        });
        db.query("SELECT id, uid, client_id, scope, payload, expire_time > CURRENT_TIMESTAMP AS active_pat "
                + "FROM tlc_pat ORDER BY id" + lock, (RowCallbackHandler) row -> {
            String client = row.getString("client_id");
            String original = row.getString("scope");
            PatRow pat = new PatRow(row.getLong("id"), row.getBoolean("active_pat"));
            count(pat.active() ? "pat.active" : "pat.expired");
            String scope = convert("pat", original, client, false, pat);
            if (scope == null) {
                return;
            }
            String raw = row.getString("payload");
            try {
                String payload = preparePayload(original, scope, raw, row.getLong("uid"), client, pat);
                if (!Objects.equals(raw, payload)) {
                    count("pat.gameCodeAdded");
                    update(db, "UPDATE tlc_pat SET scope=?, payload=? WHERE id=?", scope, payload, pat.id());
                } else if (!scope.equals(original)) {
                    update(db, "UPDATE tlc_pat SET scope=? WHERE id=?", scope, pat.id());
                }
            } catch (JsonProcessingException e) {
                error("pat.invalidJson", pat, "");
            }
        });
    }

    private void update(JdbcTemplate db, String sql, Object... args) {
        updates.add(() -> {
            if (db.update(sql, args) != 1) {
                throw new IllegalStateException("Unexpected update count");
            }
        });
    }

    private String preparePayload(String original, String scope, String raw, long uid, String client,
                                  PatRow pat) throws JsonProcessingException {
        if (raw == null) {
            return null;
        }
        ObjectNode data = object(raw);
        if (data == null || (data.has("game_code") && data.has("gameCode"))
                || (data.has("game_uid") && data.has("gameUid")) || (data.has("server_id") && data.has("serverId"))) {
            error("pat.ambiguousPayload", pat, "");
            return raw;
        }
        PatPayload payload = JSON.treeToValue(data, PatPayload.class);
        String code = payload.getGameCode();
        // 必须从转换前的独立权限推断，不能把两项读合并后的通用 PAT 变为档案 PAT。
        List<String> before = codes(original);
        String originalScope = before.size() == 1 ? OAuthScopeMigrationUtil.expandLegacyAlias(before.get(0)) : null;
        String inferred = originalScope == null ? null : switch (originalScope) {
            case "arknights-data.read", "arknights-data.write" -> PatGameTarget.AK;
            case "endfield-data.read", "endfield-data.write" -> PatGameTarget.EF;
            default -> null;
        };
        if (code != null && (!PatGameTarget.isSupported(code) || inferred != null && !code.equals(inferred))) {
            error("pat.gameCodeConflict", pat, "");
            return raw;
        }
        if (inferred != null && code == null && StringUtils.hasText(payload.getGameUid())) {
            payload.setGameCode(inferred);
            data.put(data.has("gameCode") ? "gameCode" : "game_code", inferred);
            raw = JSON.writeValueAsString(data);
        }
        PatGameTarget target = PatGameTarget.from(scope, payload);
        if (before.size() > 1 && target != null) {
            error("pat.collapsedPreset", pat, "");
        } else if (pat.active() && target != null) {
            Slot slot = new Slot(uid, client, scope, target);
            ExistingPat first = activeSlots.putIfAbsent(slot, new ExistingPat(pat.id(), originalScope));
            if (first != null) {
                if (duplicateSlots.add(slot)) {
                    count("pat.duplicateGroups");
                }
                String details = " firstId=" + first.id() + " game=" + target.gameCode() + " scope=" + scope;
                if (first.originalScope().equals(originalScope)) {
                    // 同一档案在合并前已持有多枚相同权限的 PAT，逐条保留，禁止自动吊销或合并。
                    count("pat.existingDuplicate");
                    diagnostic.accept("[dev warning] pat.existingDuplicate tlc_pat.id=" + pat.id() + details);
                } else {
                    error("pat.duplicatePreset", pat, details + " firstScope=" + first.originalScope()
                            + " originalScope=" + originalScope);
                }
            }
        }
        return raw;
    }

    private static ObjectNode object(String raw) throws JsonProcessingException {
        return JSON.readTree(raw) instanceof ObjectNode node ? node : null;
    }

    private static List<String> codes(String raw) {
        return Arrays.stream(raw.split(",")).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
    }

    private String convert(String type, String raw, String client, boolean allowAll, PatRow pat) {
        count(type + ".scanned");
        var result = OAuthScopeMigrationUtil.convert(raw);
        if (result.isEmptyAfterConversion()) {
            error(type + ".empty", pat, "");
            return null;
        }
        List<String> after = codes(result.convertedScope());
        if (after.stream().anyMatch(value -> OAuthScope.findByCode(value).isEmpty())) {
            List<String> unknown = after.stream().filter(code -> OAuthScope.findByCode(code).isEmpty())
                    .map(GameScopeMigration::describeUnknown).toList();
            error(type + ".unknown", pat, " unknown=" + unknown);
            return null;
        }
        if (after.contains("all") && !allowAll) {
            error(type + ".illegalAll", pat, "");
            return null;
        }
        // 无旧权限的记录不做格式回写。不能把无法被正式授权链路接受的客户端配置判成可上线。
        if (!result.hasLegacyScopes() && type.equals("client")
                && Arrays.stream(raw.split(",", -1)).anyMatch(code -> OAuthScope.findByCode(code).isEmpty())) {
            error("client.invalidFormat", null, "");
            return null;
        }
        if (!result.hasLegacyScopes()) {
            return raw;
        }
        count(type + ".legacy");
        affectedClients.add(client);
        List<String> before = codes(raw);
        if (!before.contains("all")) {
            for (String direction : List.of("gama-data.read", "gama-data.write")) {
                if (after.contains(direction) && !before.contains(direction)) {
                    count(type + ".expanded." + direction);
                }
            }
        }
        return result.convertedScope();
    }

    private void count(String key) {
        counts.merge(key, 1, Integer::sum);
    }

    /** scope 是历史输入，只展示短权限标识，隐藏任意文本、换行及疑似凭证。 */
    private static String describeUnknown(String value) {
        if (value.matches("[a-zA-Z][a-zA-Z-]{0,23}\\.[a-zA-Z]{1,16}")) {
            return value;
        }
        if (value.matches("(?s).*?[\\s;，；].*")) {
            return "<check-separator>";
        }
        return "<redacted>";
    }

    private void error(String key, PatRow pat, String details) {
        count(key);
        errors++;
        if (pat != null) {
            diagnostic.accept("[dev issue] " + key + " tlc_pat.id=" + pat.id()
                    + " active=" + pat.active() + details);
        }
    }
}
