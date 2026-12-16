package com.orange.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.function.ToIntFunction;

/** 仅对同类寻访记录的数据库写入开启事务，避免部分批次提交后推进增量导入的最大序号。 */
@Service
public class EfPoolRecordBatchWriter {
    private static final int BATCH_SIZE = 200;

    @Transactional
    public <T> int writeBatches(List<T> rows, String kind, ToIntFunction<List<T>> write) {
        int count = 0;
        for (int from = 0; from < rows.size(); from += BATCH_SIZE) {
            int to = Math.min(from + BATCH_SIZE, rows.size());
            try {
                count += write.applyAsInt(rows.subList(from, to));
            } catch (RuntimeException e) {
                throw new IllegalStateException(kind + "寻访记录批量写入失败：" + from + "-" + to, e);
            }
        }
        return count;
    }
}
