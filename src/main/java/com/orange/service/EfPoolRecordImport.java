package com.orange.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.util.EfPoolRecordUtil;
import com.orange.common.util.HttpClientUtil;
import com.orange.common.util.LogUtil;
import org.springframework.core.task.TaskExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/** 一次寻访导入的分页任务。请求并发执行，页面按提交顺序在调用线程中处理。 */
final class EfPoolRecordImport<P> {
    static final String LANG = "zh-cn";
    static final String SERVER_ID = "1";
    private static final int BATCH_SIZE = 200;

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
        String response = HttpClientUtil.get(url, EfPoolRecordUtil.buildHeaders());
        if (response == null) {
            return null;
        }
        try {
            return mapper.readValue(response, responseType);
        } catch (JsonProcessingException e) {
            LogUtil.error(EfPoolRecordImport.class, "寻访记录响应解析失败，接口=" + api + "，卡池=" + poolType, e);
            return null;
        }
    }

    /** 保持批次独立，某批写入失败时继续处理后续批次。 */
    static <T> int writeBatches(List<T> rows, String kind, ToIntFunction<List<T>> write) {
        int count = 0;
        for (int from = 0; from < rows.size(); from += BATCH_SIZE) {
            int to = Math.min(from + BATCH_SIZE, rows.size());
            try {
                count += write.applyAsInt(rows.subList(from, to));
            } catch (Exception e) {
                LogUtil.error(EfPoolRecordImport.class, kind + "寻访记录批量写入失败：" + from + "-" + to, e);
            }
        }
        return count;
    }
}
