package com.orange.common.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One-time conversion helper for legacy OAuth game scopes.
 *
 * <p>This class has no database, Redis, or application context dependencies. Callers can use it
 * during a dry run and then apply the returned scope to the relevant data store.</p>
 */
public final class OAuthScopeMigrationUtil {

    // 7c0e09e 将早期缩写改成全名。只识别这四个确切别名，保留档案所属游戏。
    private static final Map<String, String> EARLY_NAMES = Map.of(
            "ak-data.read", "arknights-data.read",
            "ak-data.write", "arknights-data.write",
            "ef-data.read", "endfield-data.read",
            "ef-data.write", "endfield-data.write");

    private static final Map<String, String> LEGACY_TO_PARENT = Map.of(
            "arknights-data.read", "gama-data.read",
            "arknights-data.write", "gama-data.write",
            "endfield-data.read", "gama-data.read",
            "endfield-data.write", "gama-data.write");

    private OAuthScopeMigrationUtil() {
    }

    /** 展开历史别名，不合并不同游戏，也不改变未知标识。 */
    public static String expandLegacyAlias(String code) {
        return code == null ? null : EARLY_NAMES.getOrDefault(code, code);
    }

    /** 用于区分已下线的权限与普通参数错误，不在请求链路转换权限。 */
    public static boolean isLegacyScope(String code) {
        return code != null && LEGACY_TO_PARENT.containsKey(expandLegacyAlias(code));
    }

    /** 判断已存储的权限快照是否含下线项。只检查标识，不在鉴权时扩权。 */
    public static boolean containsLegacyScope(String scopes) {
        return scopes != null && Arrays.stream(scopes.split(","))
                .map(String::trim).anyMatch(OAuthScopeMigrationUtil::isLegacyScope);
    }

    /**
     * Replaces legacy game scopes with their parent scopes, trims entries, removes blank entries,
     * and deduplicates the result while preserving the first occurrence order.
     *
     * <p>Unknown scopes are retained. This method does not validate whether {@code all} is valid
     * for a particular client because that requires client metadata.</p>
     *
     * @param scopeValue comma-separated scope value, or {@code null}
     * @return converted scope and details that callers can include in a dry-run report
     */
    public static ConversionResult convert(String scopeValue) {
        if (scopeValue == null) {
            return new ConversionResult(null, null, List.of(), List.of(), 0);
        }

        LinkedHashSet<String> convertedScopes = new LinkedHashSet<>();
        List<String> replacedScopes = new ArrayList<>();
        List<String> duplicateScopesRemoved = new ArrayList<>();
        int blankSegmentsRemoved = 0;

        for (String segment : scopeValue.split(",", -1)) {
            String trimmed = segment.trim();
            if (trimmed.isEmpty()) {
                blankSegmentsRemoved++;
                continue;
            }

            String replacement = LEGACY_TO_PARENT.get(expandLegacyAlias(trimmed));
            String normalized = replacement == null ? trimmed : replacement;
            if (replacement != null) {
                replacedScopes.add(trimmed);
            }
            if (!convertedScopes.add(normalized)) {
                duplicateScopesRemoved.add(normalized);
            }
        }

        String convertedValue = String.join(",", convertedScopes);
        return new ConversionResult(scopeValue, convertedValue, replacedScopes,
                duplicateScopesRemoved, blankSegmentsRemoved);
    }

    /** Immutable conversion output suitable for reporting before a caller writes any changes. */
    public record ConversionResult(
            String originalScope,
            String convertedScope,
            List<String> replacedScopes,
            List<String> duplicateScopesRemoved,
            int blankSegmentsRemoved) {

        public ConversionResult {
            replacedScopes = List.copyOf(replacedScopes);
            duplicateScopesRemoved = List.copyOf(duplicateScopesRemoved);
        }

        /** @return whether at least one legacy identifier or early alias was found */
        public boolean hasLegacyScopes() {
            return !replacedScopes.isEmpty();
        }

        /** @return whether normalization or legacy conversion changes the original value */
        public boolean changed() {
            return !Objects.equals(originalScope, convertedScope);
        }

        /** @return whether no scope remains after conversion */
        public boolean isEmptyAfterConversion() {
            return convertedScope == null || convertedScope.isEmpty();
        }
    }
}
