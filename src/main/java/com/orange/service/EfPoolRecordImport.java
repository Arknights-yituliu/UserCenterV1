package com.orange.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.util.EfPoolRecordUtil;
import com.orange.common.util.HttpClientUtil;
import org.springframework.core.task.TaskExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;

/** 一次寻访导入的分页任务。请求并发执行，页面按提交顺序在调用线程中处理。 */
final class EfPoolRecordImport<P> {
    static final String LANG = "zh-cn";
    static final String SERVER_ID = "1";

    private final TaskExecutor executor;
    private final List<CompletableFuture<P>> pages = new ArrayList<>();

    EfPoolRecordImport(TaskExecutor executor) {
        this.executor = executor;
    }

    void submit(String lastSeqId, Integer existingMaxSeqId, Function<String, P> fetch) {
        for (String seqId : EfPoolRecordUtil.initSeqIdList(lastSeqId, existingMaxSeqId)) {
            pages.add(CompletableFuture.supplyAsync(() -> fetch.apply(seqId), executor));
        }
    }

    void forEachPage(Consumer<P> consume) {
        CompletableFuture.allOf(pages.toArray(CompletableFuture[]::new)).join();
        for (CompletableFuture<P> page : pages) {
            consume.accept(page.join());
        }
    }

    static <R> R request(String api, String token, String poolType, String seqId,
                         ObjectMapper mapper, Class<R> responseType) {
        String url = api + "?lang=" + LANG
                + (poolType == null ? "" : "&pool_type=" + poolType)
                + "&token=" + EfPoolRecordUtil.encodeToken(token) + "&server_id=" + SERVER_ID
                + (seqId == null ? "" : "&seq_id=" + seqId);
        // 首屏和历史页共用一次重试，成功的空列表不重试。
        String reason = "请求失败";
        for (int attempt = 0; attempt < 2 && !Thread.currentThread().isInterrupted(); attempt++) {
            String response = HttpClientUtil.get(url, EfPoolRecordUtil.buildHeaders(), true);
            if (response == null) {
                reason = "请求失败";
                continue;
            }
            try {
                JsonNode page = mapper.readTree(response);
                if ("0".equals(page.path("code").asText()) && page.path("data").path("list").isArray()) {
                    return mapper.treeToValue(page, responseType);
                }
                reason = "响应状态或列表异常";
            } catch (JsonProcessingException e) {
                reason = "响应解析失败";
            }
        }
        throw new IllegalStateException("寻访记录" + reason + "，接口=" + api + "，卡池=" + poolType + "，序号=" + seqId);
    }
}
