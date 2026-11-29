package com.orange.service.impl;

import com.orange.entity.po.AkOperatorStateCustom;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import com.orange.mapper.ak.AkOperatorStateCustomMapper;
import com.orange.mapper.ak.AkAccountBindingCustomMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 个人存档干员数据保存写事务执行器
 *
 * <p>独立成 Bean 是为了让 {@code @Transactional} 生效（Spring 自调用不走代理），
 * 并由调用方在唯一键冲突/死锁时整事务回滚后重试。</p>
 *
 * <p>单个事务内完成：读取存档中的现有记录 → 逐条比对 → 批量插入新增行、
 * 按行 ID 更新属性变化行，完全相同的行不写库。</p>
 *
 * @author UserCenter
 */
@Component
public class AkOperatorStateCustomSaveExecutor {

    /** 提交条数达到该阈值时改为按存档 全量读取，避免超长 IN 列表 */
    private static final int FULL_SCAN_THRESHOLD = 100;

    /** 批量插入每条 SQL 的行数 */
    private static final int INSERT_BATCH_SIZE = 100;

    private final AkAccountBindingCustomMapper customBindingMapper;
    private final AkOperatorStateCustomMapper customOperatorMapper;

    /**
     * 构造器注入 Mapper
     *
     * @param customOperatorMapper 个人存档干员数据 Mapper
     */
    public AkOperatorStateCustomSaveExecutor(AkOperatorStateCustomMapper customOperatorMapper, AkAccountBindingCustomMapper customBindingMapper) {
        this.customBindingMapper = customBindingMapper;
        this.customOperatorMapper = customOperatorMapper;
    }

    /**
     * 在一个写事务内保存用户的个人存档干员数据
     *
     * @param uid       用户中心 UID
     * @param submitted 本次提交的干员记录（已归一化，数值字段与 owned 非空）
     * @return 新增/更新/未变更条数统计
     */
    @Transactional(rollbackFor = Exception.class)
    public OperatorSaveResultVO save(Long uid, String subaccountUid, List<AkOperatorStateCustom> submitted) {
        long profileId = AkSubaccountUid.requireExisting(customBindingMapper.lockId(uid, subaccountUid));
        Map<String, AkOperatorStateCustom> existingMap = loadExisting(subaccountUid, submitted);
        LocalDateTime now = LocalDateTime.now();
        List<AkOperatorStateCustom> toInsert = new ArrayList<>();
        List<AkOperatorStateCustom> toUpdate = new ArrayList<>();
        int unchangedCount = 0;

        for (AkOperatorStateCustom item : submitted) {
            item.setSubaccountUid(subaccountUid);
            AkOperatorStateCustom existing = existingMap.get(item.getOperatorId());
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
            customOperatorMapper.batchInsert(toInsert.subList(from, to));
        }
        for (AkOperatorStateCustom record : toUpdate) {
            customOperatorMapper.updateCustom(record);
        }
        if (!toInsert.isEmpty() || !toUpdate.isEmpty()) {
            customBindingMapper.touch(profileId);
        }
        return new OperatorSaveResultVO(toInsert.size(), toUpdate.size(), unchangedCount);
    }

    /**
     * 读取本次提交涉及的现有个人存档记录并按干员编码建立内存映射
     *
     * <p>完整上传时按存档 一次取全部；少量上传时按 operator_id IN (...) 点查。</p>
     *
     * @param subaccountUid 子账号 UID
     * @param submitted 本次提交的干员记录
     * @return 干员编码到现有记录的映射
     */
    private Map<String, AkOperatorStateCustom> loadExisting(String subaccountUid, List<AkOperatorStateCustom> submitted) {
        List<AkOperatorStateCustom> rows;
        if (submitted.size() >= FULL_SCAN_THRESHOLD) {
            rows = customOperatorMapper.selectBySubaccountUid(subaccountUid);
        } else {
            List<String> operatorIds = new ArrayList<>(submitted.size());
            for (AkOperatorStateCustom item : submitted) {
                operatorIds.add(item.getOperatorId());
            }
            rows = customOperatorMapper.selectBySubaccountUidAndIds(subaccountUid, operatorIds);
        }
        Map<String, AkOperatorStateCustom> existingMap = new HashMap<>(Math.max(16, rows.size() * 2));
        for (AkOperatorStateCustom row : rows) {
            existingMap.put(row.getOperatorId(), row);
        }
        return existingMap;
    }

    /**
     * 逐字段比较干员属性是否完全相同（先归一化再比较，null 与 0 等价）
     *
     * @param existing  数据库当前值
     * @param submitted 本次提交值
     * @return 是否无需更新
     */
    private boolean isSameState(AkOperatorStateCustom existing, AkOperatorStateCustom submitted) {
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
                && sameValue(existing.getPotentialRank(), submitted.getPotentialRank());
    }

    /**
     * 数值比较（null 按 0 处理）
     *
     * @param left  左值
     * @param right 右值
     * @return 是否相等
     */
    private boolean sameValue(Integer left, Integer right) {
        return (left == null ? 0 : left) == (right == null ? 0 : right);
    }
}
