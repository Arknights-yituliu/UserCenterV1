package com.orange.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 仅供任务表排错。保留响应结构和已知诊断字段，不保存流水明细值、身份信息或凭据。 */
final class EfIncomeErrorResponse {
    private static final int MAX_LENGTH = 16_384;
    private static final TextNode MASK = TextNode.valueOf("***");
    private static final Set<String> NUMERIC = Set.of("code", "status", "errno", "retcode", "changeType",
            "changeReason", "currencyType", "hasNext", "total", "limit");
    private static final Pattern FIELD = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_-]{0,39}");
    private static final Pattern SENSITIVE = Pattern.compile(
            "token|cookie|authorization|password|secret|session|credential|signature|api.?key", Pattern.CASE_INSENSITIVE);
    private static final Pattern MESSAGE = Pattern.compile(
            "[\\p{IsHan}，。！？、：；（） ,.!?]{1,160}|(?:[45][0-9]{2} )?(?:Bad Gateway|Service Unavailable|"
                    + "Gateway Timeout|Internal Server Error|Unauthorized|Forbidden|Too Many Requests|"
                    + "Bad Request|Invalid Token|Token Expired|Invalid Parameters?|Not Found|OK|Success)",
            Pattern.CASE_INSENSITIVE);

    private EfIncomeErrorResponse() {}

    static String snapshot(JsonNode root) {
        String result = filter(root, "", 0).toString();
        if (result.length() <= MAX_LENGTH) return result;
        // 大响应仍保留顶层诊断信息，避免截断 JSON。
        var summary = JsonNodeFactory.instance.objectNode().put("_truncated", true);
        for (String key : List.of("code", "status", "msg", "message", "error")) {
            if (root.path(key).isValueNode()) summary.set(key, filter(root.get(key), key, 1));
        }
        return summary.toString();
    }

    private static JsonNode filter(JsonNode node, String name, int depth) {
        if (depth > 8 || SENSITIVE.matcher(name).find()) return MASK;
        if (node.isObject()) {
            var result = JsonNodeFactory.instance.objectNode();
            var fields = node.fields();
            while (fields.hasNext() && result.size() < 40) {
                var field = fields.next();
                String key = field.getKey();
                if (FIELD.matcher(key).matches()) result.set(key, filter(field.getValue(), key, depth + 1));
            }
            if (fields.hasNext()) result.put("_truncated", true);
            return result;
        }
        if (node.isArray()) {
            var result = JsonNodeFactory.instance.arrayNode();
            for (int i = 0; i < Math.min(node.size(), 10); i++) {
                result.add(filter(node.get(i), "", depth + 1));
            }
            if (node.size() > 10) result.add("[truncated]");
            return result;
        }
        if (node.isNull() || node.isBoolean()) return node;
        if (NUMERIC.contains(name) && node.asText().matches("-?[0-9]{1,10}")) return node;
        if (("msg".equals(name) || "message".equals(name) || "error".equals(name))
                && node.isTextual() && MESSAGE.matcher(node.textValue()).matches()) return node;
        return MASK;
    }

    // HTML 和损坏的 JSON 可能夹带个人数据，不能直接回退到原文。
    static String plainText(String body) {
        String text = body.strip();
        if (MESSAGE.matcher(text).matches()) return text;
        String type = text.startsWith("<") ? "HTML/XML" : "非 JSON";
        return "[" + type + "，" + body.length() + " 字符，正文已隐藏]";
    }
}
