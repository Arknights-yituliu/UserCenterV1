package com.orange.service.impl;

import com.orange.common.context.PatContext;
import com.orange.common.enums.AkAccountSource;
import com.orange.common.util.PatGameTarget;
import com.orange.entity.po.AkOperatorStateCustom;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import com.orange.mapper.ak.AkAccountBindingCustomMapper;
import com.orange.mapper.ak.AkOperatorStateCustomMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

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
        Long current = customBindingMapper.lockId(uid, subaccountUid);
        PatContext.verifyBinding(PatGameTarget.AK, target -> {
            String stored = customBindingMapper.lockSource(uid, subaccountUid);
            target.requireMatch(subaccountUid, AkAccountSource.customProfileSource(stored));
            return current;
        });
        long profileId = AkSubaccountUid.requireExisting(current);
        List<AkOperatorStateCustom> rows = submitted.size() >= AkOperatorBatch.FULL_SCAN_THRESHOLD
                ? customOperatorMapper.selectBySubaccountUid(subaccountUid)
                : customOperatorMapper.selectBySubaccountUidAndIds(subaccountUid, AkOperatorBatch.ids(submitted));
        submitted.forEach(row -> row.setSubaccountUid(subaccountUid));
        OperatorSaveResultVO result = AkOperatorBatch.save(submitted, rows,
                customOperatorMapper::batchInsert, customOperatorMapper::updateCustom);
        if (result.getCreatedCount() > 0 || result.getUpdatedCount() > 0) {
            customBindingMapper.touch(profileId);
        }
        return result;
    }
}
