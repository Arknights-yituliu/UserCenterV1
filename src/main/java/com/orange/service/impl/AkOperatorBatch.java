package com.orange.service.impl;

import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.LogUtil;
import com.orange.entity.po.AkOperatorProgress;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 干员的差量写入。事务和账号绑定由各来源的执行器管理。 */
final class AkOperatorBatch {
    static final int FULL_SCAN_THRESHOLD = 100;
    private static final int INSERT_BATCH_SIZE = 100;
    private static final int MAX_RETRIES = 2;

    private AkOperatorBatch() {}

    static OperatorSaveResultVO retry(Supplier<String> account, Supplier<OperatorSaveResultVO> save) {
        for (int attempt = 0; ; attempt++) {
            try {
                return save.get();
            } catch (DuplicateKeyException | PessimisticLockingFailureException e) {
                if (attempt >= MAX_RETRIES) {
                    LogUtil.warn(AkOperatorBatch.class, "干员数据保存冲突重试耗尽, {}, attempts={}",
                            account.get(), attempt + 1, e);
                    throw new BusinessException(ResultCode.OPERATOR_SAVE_CONFLICT);
                }
                LogUtil.info(AkOperatorBatch.class, "干员数据保存冲突，回滚后重试整个请求, {}, attempt={}",
                        account.get(), attempt + 1);
            }
        }
    }

    static List<String> ids(List<? extends AkOperatorProgress> rows) {
        return rows.stream().map(AkOperatorProgress::getOperatorId).toList();
    }

    static <T extends AkOperatorProgress> OperatorSaveResultVO save(
            List<T> submitted, List<T> rows, Consumer<List<T>> insert, Consumer<T> update) {
        Map<String, T> existingMap = new HashMap<>(Math.max(16, rows.size() * 2));
        for (T row : rows) {
            existingMap.put(row.getOperatorId(), row);
        }

        LocalDateTime now = LocalDateTime.now();
        List<T> toInsert = new ArrayList<>();
        List<T> toUpdate = new ArrayList<>();
        int unchangedCount = 0;

        for (T item : submitted) {
            T existing = existingMap.get(item.getOperatorId());
            if (existing == null) {
                item.setUpdatedAt(now);
                toInsert.add(item);
                continue;
            }
            if (isSameState(existing, item)) {
                unchangedCount++;
                continue;
            }
            item.setId(existing.getId());
            item.setUpdatedAt(now);
            toUpdate.add(item);
        }

        for (int from = 0; from < toInsert.size(); from += INSERT_BATCH_SIZE) {
            int to = Math.min(from + INSERT_BATCH_SIZE, toInsert.size());
            insert.accept(toInsert.subList(from, to));
        }
        toUpdate.forEach(update);
        return new OperatorSaveResultVO(toInsert.size(), toUpdate.size(), unchangedCount);
    }

    private static boolean isSameState(AkOperatorProgress existing, AkOperatorProgress submitted) {
        return sameValue(existing.getOwned(), submitted.getOwned())
                && sameValue(existing.getRarity(), submitted.getRarity())
                && sameValue(existing.getLevel(), submitted.getLevel())
                && sameValue(existing.getEvolvePhase(), submitted.getEvolvePhase())
                && sameValue(existing.getMainSkillLevel(), submitted.getMainSkillLevel())
                && sameValue(existing.getSkill1(), submitted.getSkill1())
                && sameValue(existing.getSkill2(), submitted.getSkill2())
                && sameValue(existing.getSkill3(), submitted.getSkill3())
                && sameValue(existing.getEquipX(), submitted.getEquipX())
                && sameValue(existing.getEquipY(), submitted.getEquipY())
                && sameValue(existing.getEquipD(), submitted.getEquipD())
                && sameValue(existing.getEquipA(), submitted.getEquipA())
                && sameValue(existing.getEquipB(), submitted.getEquipB())
                && sameValue(existing.getPotentialRank(), submitted.getPotentialRank())
                && (submitted.getFavorPercent() == null || sameValue(existing.getFavorPercent(), submitted.getFavorPercent()));
    }

    // 旧数据的空属性与显式 0 等价。
    static boolean sameValue(Integer left, Integer right) {
        return (left == null ? 0 : left) == (right == null ? 0 : right);
    }
}
