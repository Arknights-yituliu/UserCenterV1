package com.orange.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.entity.dto.efpool.EfEndfieldUserInfoDTO;
import com.orange.entity.dto.efplayer.EfGachaIncomeEntry;
import com.orange.entity.dto.efplayer.EfGachaIncomeSaveRequest;
import com.orange.mapper.ef.EfAccountBindingMapper;
import com.orange.common.util.LogUtil;
import com.orange.mapper.ef.EfGachaIncomeTaskMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

@Service
public class EfIncomeSync {
    private static final String CUSTOMER_CENTER = "https://customer-service.hypergryph.com";
    private static final URI API = URI.create(CUSTOMER_CENTER + "/api/center/open/v1/endfield/game_logs/currency");
    private static final List<String> TYPES = List.of("stone", "jade", "quota");
    private static final List<String> REASONS = List.of("其他", "其他", "邮件", "源石交易所", "组合包", "月卡购买",
            "源石配给", "嵌晶玉兑换", "武库配额兑换", "理智恢复", "干员寻访", "寻访结余", "协议通行证",
            "任务", "探索", "副本", "活动", "醚质提交", "行动手册", "日常活跃", "权限等阶", "月卡领取",
            "信用交易所", "通行证等级", "系统奖励", "武库交易所");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final EfGachaIncomeTaskMapper tasks;
    private static final List<String> LABELS = List.of("源石", "嵌晶玉", "武库配额");
    private final EfGachaIncomeService income;
    private final EfAccountBindingMapper bindings;
    private final ObjectMapper json;

    public record Status(String id, String state, int pages, int inserted, long started) {}

    public EfIncomeSync(EfGachaIncomeService income, EfAccountBindingMapper bindings, ObjectMapper json,
                        EfGachaIncomeTaskMapper tasks) {
        this.tasks = tasks;
        this.income = income;
        this.bindings = bindings;
        this.json = json;
    }

    void register(long uid, String id) {
        tasks.create(uid, id, System.currentTimeMillis());
    }

    void fail(long uid, String id, String reason) {
        finish(uid, id, 0, 0, reason);
    }

    private boolean finish(long uid, String id, int pages, int inserted, String reason) {
        return finish(uid, id, pages, inserted, reason, null);
    }

    private boolean finish(long uid, String id, int pages, int inserted, String reason, String response) {
        if (tasks.finish(uid, id, reason == null ? "done" : "failed", reason, response, pages, inserted,
                System.currentTimeMillis()) == 0) return false;
        if (reason != null) {
            LogUtil.warn(EfIncomeSync.class, "抽卡资源导入失败，任务 {}，累计新增 {} 条，原因 {}", id, inserted, reason);
        }
        return true;
    }

    // 正常任务限时 15 分钟，额外留出收尾时间，避免进程异常退出后一直显示运行中。
    @Scheduled(fixedDelay = 60000)
    public void expireResults() {
        long now = System.currentTimeMillis();
        int expired = tasks.expire(now - Duration.ofMinutes(20).toMillis(), now);
        if (expired > 0) LogUtil.warn(EfIncomeSync.class, "已将 {} 个超时的抽卡资源任务标记为失败", expired);
    }

    public Status status(long uid, String id) {
        var job = tasks.find(uid, id);
        if (job == null) throw new BusinessException(ResultCode.PARAM_ERROR);
        return new Status(job.id(), job.state(), job.pages(), job.inserted(), job.started());
    }

    void sync(long uid, String id, String token, EfEndfieldUserInfoDTO user) {
        long start = System.currentTimeMillis();
        int pages = 0, inserted = 0;
        String stage = "准备角色数据";
        LogUtil.info(EfIncomeSync.class, "开始导入抽卡资源，任务 {}", id);
        try {
            String role = user.getRoleId();
            if (tasks.bindRole(uid, id, role) == 0) return;
            var job = status(uid, id);
            bindings.ensureIncomeBinding(role, uid, user.getNickName());
            Set<String> known = new HashSet<>(income.keys(uid, role, "1"));
            for (int type = 1; type <= TYPES.size(); type++) {
                String key = TYPES.get(type - 1);
                String label = LABELS.get(type - 1);
                Set<String> seen = new HashSet<>();
                String cursor = "";
                do {
                    stage = label + "分页检查";
                    if (!seen.add(cursor) || seen.size() > 500) throw new IllegalStateException();
                    if (System.currentTimeMillis() - job.started() > 900000) {
                        finish(uid, id, pages, inserted, "任务超时");
                        return;
                    }
                    if (pages > 0) Thread.sleep(120);
                    stage = "拉取" + label;
                    Page page = fetch(type, cursor, token, user);
                    stage = "保存" + label;
                    List<EfGachaIncomeEntry> fresh = page.rows.stream()
                            .filter(row -> known.add(key + ":" + row.seqId())).toList();
                    if (!fresh.isEmpty()) inserted += income.save(uid, new EfGachaIncomeSaveRequest(role, "1", fresh));
                    cursor = page.next;
                    pages++;
                } while (!cursor.isEmpty());
                if (tasks.progress(uid, id, pages, inserted) == 0) return;
                LogUtil.info(EfIncomeSync.class, "抽卡资源导入，任务 {}，已完成 {}/{}（{}），累计新增 {} 条",
                        id, type, TYPES.size(), label, inserted);
            }
        } catch (InterruptedException ex) {
            finish(uid, id, pages, inserted, "任务中断");
            Thread.currentThread().interrupt();
            return;
        } catch (Exception ex) {
            // 日志仅使用受控摘要，脱敏响应只写入本次失败的任务。
            if (ex instanceof IncomeFailure failure) {
                finish(uid, id, pages, inserted, stage + "失败 " + failure.getMessage(), failure.response);
            } else {
                finish(uid, id, pages, inserted, stage + "失败 " + ex.getClass().getSimpleName());
            }
            return;
        }
        if (finish(uid, id, pages, inserted, null)) {
            LogUtil.info(EfIncomeSync.class, "抽卡资源导入完成，任务 {}，共新增 {} 条，耗时 {} ms",
                    id, inserted, System.currentTimeMillis() - start);
        }
    }

    Page fetch(int type, String cursor, String token, EfEndfieldUserInfoDTO user)
            throws java.io.IOException, InterruptedException {
        Map<String,Object> body = new HashMap<>(Map.of("currencyType", type, "changeType", 0, "limit", 10));
        if (!cursor.isEmpty()) body.put("seqId", cursor);
        String payload = json.writeValueAsString(body);
        var request = buildRequest(payload, token, user.getU8Token());
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        return decode(response.statusCode(), response.body(), TYPES.get(type - 1));
    }

    Page decode(int status, String body, String key) {
        String httpError = status == 200 ? null : "HTTP " + status;
        if (body == null || body.isBlank()) {
            throw new IncomeFailure(httpError == null ? "响应正文为空" : httpError);
        }
        JsonNode root;
        try {
            root = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
        } catch (JsonProcessingException ex) {
            throw new IncomeFailure(httpError == null ? "响应不是有效 JSON" : httpError,
                    EfIncomeErrorResponse.plainText(body));
        }
        try {
            if (httpError != null) throw new IncomeFailure(httpError);
            return parse(root, key);
        } catch (IncomeFailure failure) {
            throw new IncomeFailure(failure.getMessage(), EfIncomeErrorResponse.snapshot(root));
        }
    }

    static HttpRequest buildRequest(String payload, String token, String roleToken) {
        try {
            return HttpRequest.newBuilder(API).timeout(Duration.ofSeconds(12))
                .header("Origin", CUSTOMER_CENTER)
                .header("Referer", CUSTOMER_CENTER + "/app/endfield/gamelogs")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/125.0.6422.112 Safari/537.36")
                .header("Content-Type", "application/json").header("x-hg-language", "zh-cn")
                .header("x-account-token", token).header("x-role-token", roleToken)
                .header("x-role-server-id", "1")
                .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        } catch (IllegalArgumentException ex) {
            throw new IncomeFailure("请求参数或请求头格式无效");
        }
    }

    private static final class IncomeFailure extends IllegalArgumentException {
        private final String response;

        private IncomeFailure(String detail) {
            this(detail, null);
        }

        private IncomeFailure(String detail, String response) {
            super(detail);
            this.response = response;
        }
    }

    record Page(List<EfGachaIncomeEntry> rows, String next) {}

    static Page parse(JsonNode root, String key) {
        if (root == null || !root.isObject()) throw new IncomeFailure("响应不是 JSON 对象");
        if (root.has("code") && root.path("code").asInt(-1) != 0) {
            String code = root.path("code").asText();
            throw new IncomeFailure(code.matches("-?[0-9]{1,10}") ? "上游 code=" + code : "上游 code 格式异常");
        }
        JsonNode data = root.has("data") ? root.path("data") : root;
        JsonNode list = data.path("list");
        if (!list.isArray()) {
            String path = root.has("data") ? "data.list" : "list";
            String status = root.path("status").asText();
            String detail = status.matches("-?[0-9]{1,10}") ? " status=" + status : "";
            throw new IncomeFailure("响应 " + path + " 类型异常 " + list.getNodeType()
                    + "，父节点 " + data.getNodeType() + detail);
        }
        List<EfGachaIncomeEntry> rows = new ArrayList<>();
        for (JsonNode item : list) {
            String seq = item.path("seqId").asText("");
            long time = item.path("changeTime").asLong();
            long amount = Math.abs(item.path("changeNum").asLong());
            int reason = item.path("changeReason").asInt();
            int direction = item.path("changeType").asInt();
            int index = rows.size() + 1;
            if (seq.isBlank() || seq.length() > 128) throw invalidField(item, index, "seqId");
            if (time <= 0) throw invalidField(item, index, "changeTime");
            if (amount <= 0 || amount > Integer.MAX_VALUE) throw invalidField(item, index, "changeNum");
            if (direction != 1 && direction != 2) throw invalidField(item, index, "changeType");
            rows.add(new EfGachaIncomeEntry(seq, key, time < 100000000000L ? time * 1000 : time,
                    direction == 1 ? amount : -amount,
                    reason > 1 && reason < REASONS.size() ? REASONS.get(reason) : "其他"));
        }
        boolean more = data.path("hasNext").asBoolean() || data.path("hasNext").asInt() == 1;
        if (more && rows.isEmpty()) throw new IncomeFailure("hasNext 为真但流水为空");
        return new Page(rows, more ? rows.get(rows.size()-1).seqId() : "");
    }

    private static IncomeFailure invalidField(JsonNode item, int index, String field) {
        return new IncomeFailure("本批第 " + index + " 条 " + field + " 无效，类型 " + item.path(field).getNodeType());
    }
}
