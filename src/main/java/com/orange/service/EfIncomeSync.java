package com.orange.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.entity.dto.efpool.EfEndfieldUserInfoDTO;
import com.orange.entity.dto.efplayer.EfGachaIncomeEntry;
import com.orange.entity.dto.efplayer.EfGachaIncomeSaveRequest;
import com.orange.mapper.ef.EfAccountBindingMapper;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

@Service
public class EfIncomeSync {
    private static final URI API = URI.create("https://customer-service.hypergryph.com/api/center/open/v1/endfield/game_logs/currency");
    private static final List<String> TYPES = List.of("stone", "jade", "quota");
    private static final List<String> REASONS = List.of("其他", "其他", "邮件", "源石交易所", "组合包", "月卡购买",
            "源石配给", "嵌晶玉兑换", "武库配额兑换", "理智恢复", "干员寻访", "寻访结余", "协议通行证",
            "任务", "探索", "副本", "活动", "醚质提交", "行动手册", "日常活跃", "权限等阶", "月卡领取",
            "信用交易所", "通行证等级", "系统奖励", "武库交易所");
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Map<JobKey, Status> jobs = new ConcurrentHashMap<>();
    private final EfGachaIncomeService income;
    private final EfAccountBindingMapper bindings;
    private final ObjectMapper json;

    private record JobKey(long uid, String id) {}
    public record Status(String id, String state, int pages, int inserted, long started) {}

    public EfIncomeSync(EfGachaIncomeService income, EfAccountBindingMapper bindings, ObjectMapper json) {
        this.income = income;
        this.bindings = bindings;
        this.json = json;
    }

    void register(long uid, String id) {
        jobs.put(new JobKey(uid, id), new Status(id, "running", 0, 0, System.currentTimeMillis()));
    }

    void discard(long uid, String id) {
        jobs.remove(new JobKey(uid, id));
    }

    void fail(long uid, String id) {
        jobs.computeIfPresent(new JobKey(uid, id), (key, job) ->
                new Status(id, "failed", 0, 0, job.started));
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 60000)
    public void expireResults() {
        long cutoff = System.currentTimeMillis() - 1800000;
        jobs.values().removeIf(job -> !job.state.equals("running") && job.started < cutoff);
    }

    public Status status(long uid, String id) {
        Status job = jobs.get(new JobKey(uid, id));
        if (job == null) throw new BusinessException(ResultCode.PARAM_ERROR);
        return job;
    }

    void sync(long uid, String id, String token, EfEndfieldUserInfoDTO user) {
        JobKey jobKey = new JobKey(uid, id);
        Status job = jobs.get(jobKey);
        int pages = 0, inserted = 0;
        String state = "failed";
        try {
            String role = user.getRoleId();
            bindings.ensureIncomeBinding(role, uid, user.getNickName());
            Set<String> known = new HashSet<>(income.keys(uid, role, "1"));
            for (int type = 1; type <= 3; type++) {
                String key = TYPES.get(type - 1);
                Set<String> seen = new HashSet<>();
                String cursor = "";
                do {
                    if (!seen.add(cursor) || seen.size() > 500 || System.currentTimeMillis() - job.started > 900000)
                        throw new IllegalStateException();
                    if (pages > 0) Thread.sleep(120);
                    Map<String,Object> body = new HashMap<>(Map.of("currencyType", type, "changeType", 0, "limit", 10));
                    if (!cursor.isEmpty()) body.put("seqId", cursor);
                    var request = HttpRequest.newBuilder(API).timeout(Duration.ofSeconds(12))
                            .header("Content-Type", "application/json").header("x-hg-language", "zh-cn")
                            .header("x-account-token", token).header("x-role-token", user.getU8Token())
                            .header("x-role-server-id", "1")
                            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
                    var response = http.send(request, HttpResponse.BodyHandlers.ofString());
                    if (response.statusCode() != 200) throw new IllegalStateException();
                    Page page = parse(json.readTree(response.body()), key);
                    List<EfGachaIncomeEntry> fresh = page.rows.stream()
                            .filter(row -> known.add(key + ":" + row.seqId())).toList();
                    if (!fresh.isEmpty()) inserted += income.save(uid, new EfGachaIncomeSaveRequest(role, "1", fresh));
                    cursor = page.next;
                    jobs.put(jobKey, new Status(job.id, "running", ++pages, inserted, job.started));
                } while (!cursor.isEmpty());
            }
            state = "done";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // Never expose upstream responses or request credentials in a job result.
        } finally {
            jobs.put(jobKey, new Status(job.id, state, pages, inserted, job.started));
        }
    }

    record Page(List<EfGachaIncomeEntry> rows, String next) {}

    static Page parse(JsonNode root, String key) {
        JsonNode data = root.has("data") ? root.path("data") : root;
        JsonNode list = data.path("list");
        if ((root.has("code") && root.path("code").asInt(-1) != 0) || !list.isArray())
            throw new IllegalArgumentException();
        List<EfGachaIncomeEntry> rows = new ArrayList<>();
        for (JsonNode item : list) {
            String seq = item.path("seqId").asText("");
            long time = item.path("changeTime").asLong();
            long amount = Math.abs(item.path("changeNum").asLong());
            int reason = item.path("changeReason").asInt();
            int direction = item.path("changeType").asInt();
            if (seq.isBlank() || seq.length() > 128 || time <= 0 || amount <= 0 || amount > Integer.MAX_VALUE
                    || (direction != 1 && direction != 2)) throw new IllegalArgumentException();
            rows.add(new EfGachaIncomeEntry(seq, key, time < 100000000000L ? time * 1000 : time,
                    direction == 1 ? amount : -amount,
                    reason > 1 && reason < REASONS.size() ? REASONS.get(reason) : "其他"));
        }
        boolean more = data.path("hasNext").asBoolean() || data.path("hasNext").asInt() == 1;
        if (more && rows.isEmpty()) throw new IllegalArgumentException();
        return new Page(rows, more ? rows.get(rows.size()-1).seqId() : "");
    }
}
