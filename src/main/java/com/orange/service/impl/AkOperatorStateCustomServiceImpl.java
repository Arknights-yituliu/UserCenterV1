package com.orange.service.impl;

import com.orange.common.enums.AkAccountSource;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.exception.RateLimitedException;
import com.orange.common.util.LogUtil;
import com.orange.common.util.RedisKeyUtil;
import com.orange.common.util.SignUtil;
import com.orange.entity.dto.akoperator.OperatorItemRequest;
import com.orange.entity.po.AkAccountBindingCustom;
import com.orange.entity.po.AkOperatorStateCustom;
import com.orange.entity.vo.akoperator.AkProfileCreateResultVO;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import com.orange.entity.vo.akoperator.OperatorVO;
import com.orange.mapper.ak.AkOperatorStateCustomMapper;
import com.orange.mapper.ak.AkAccountBindingCustomMapper;
import com.orange.mapper.ak.AkDefaultSourceMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import com.orange.service.AkOperatorStateCustomService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 个人存档干员数据服务实现
 *
 * <p>归属：uid 取自可信登录上下文，不接受客户端指定；每份存档使用独立的干员明细。</p>
 *
 * <p>保存顺序：参数校验与归一化 → 写事务内比对后增量写入，遇唯一键冲突或死锁时
 * 整事务回滚后重试，仍失败返回业务码 40004。</p>
 *
 * @author UserCenter
 */
@Service
public class AkOperatorStateCustomServiceImpl implements AkOperatorStateCustomService {

    /** 唯一键冲突/死锁时整事务回滚后的最大重试次数（不含首次执行） */
    private static final int SAVE_MAX_RETRY = 2;
    private static final String CREATE_RATE_LIMIT_BIZ = "ak-profile-create";
    private static final Duration CREATE_RATE_LIMIT_WINDOW = Duration.ofSeconds(10);

    private final AkAccountBindingCustomMapper customBindingMapper;
    private final AkDefaultSourceMapper defaults;
    private final AkOperatorStateCustomMapper customOperatorMapper;
    private final AkOperatorStateCustomSaveExecutor saveExecutor;
    private final StringRedisTemplate stringRedisTemplate;

    /**
     * 构造器注入依赖
     *
     * @param customOperatorMapper 个人存档干员数据 Mapper
     * @param saveExecutor 写事务执行器（独立 Bean 保证 @Transactional 生效）
     */
    public AkOperatorStateCustomServiceImpl(AkOperatorStateCustomMapper customOperatorMapper,
                                            AkOperatorStateCustomSaveExecutor saveExecutor,
                                            AkAccountBindingCustomMapper customBindingMapper, AkDefaultSourceMapper defaults,
                                            StringRedisTemplate stringRedisTemplate) {
        this.customBindingMapper = customBindingMapper;
        this.defaults = defaults;
        this.customOperatorMapper = customOperatorMapper;
        this.saveExecutor = saveExecutor;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AkProfileCreateResultVO createProfile(Long uid, String subaccountUid, String source, String note) {
        AkSubaccountUid.validate(uid, subaccountUid);
        acquireCreateQuota(subaccountUid);
        AkAccountBindingCustom binding = customBindingMapper.findByOwnerAndSubaccountUid(uid, subaccountUid);
        if (binding == null) {
            AkSubaccountUid.validateForCreation(uid, subaccountUid);
            if (AkAccountSource.SKLAND.matches(source)) {
                throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "skland 是森空岛保留来源");
            }
            binding = new AkAccountBindingCustom();
            binding.setOwnerUid(uid);
            binding.setSubaccountUid(subaccountUid);
            binding.setSource(source == null ? AkAccountSource.CUSTOM.getValue() : source);
            binding.setNote(note);
            try {
                customBindingMapper.insert(binding);
            } catch (DuplicateKeyException e) {
                // 另一请求先建档时，重新读取其已提交的存档。
                binding = customBindingMapper.findByOwnerAndSubaccountUid(uid, subaccountUid);
                if (binding == null) {
                    throw e;
                }
            }
        }
        return new AkProfileCreateResultVO(binding.getSubaccountUid(), binding.getSource());
    }

    private void acquireCreateQuota(String subaccountUid) {
        String key = RedisKeyUtil.rate(CREATE_RATE_LIMIT_BIZ, SignUtil.sha256(subaccountUid));
        Boolean acquired;
        try {
            // 同一条 Redis 命令占用名额并设置过期时间，两个入口与所有实例共用窗口。
            acquired = stringRedisTemplate.opsForValue().setIfAbsent(key, "1", CREATE_RATE_LIMIT_WINDOW);
        } catch (DataAccessException e) {
            LogUtil.error(AkOperatorStateCustomServiceImpl.class, "个人存档创建限流设施不可用, key={}", key, e);
            throw new BusinessException(ResultCode.RATE_LIMITER_UNAVAILABLE);
        }
        if (acquired == null) {
            throw new BusinessException(ResultCode.RATE_LIMITER_UNAVAILABLE);
        }
        if (!acquired) {
            throw new RateLimitedException(ResultCode.AK_PROFILE_CREATE_RATE_LIMITED, CREATE_RATE_LIMIT_WINDOW.toSeconds());
        }
    }

    @Override
    @Transactional
    public void deleteProfile(Long uid, String subaccountUid, String source) {
        AkSubaccountUid.validate(uid, subaccountUid);
        long id = AkSubaccountUid.requireExisting(customBindingMapper.lockId(uid, subaccountUid));
        if (source != null) {
            AkSubaccountUid.requireMatchingSource(source, customBindingMapper.lockSource(uid, subaccountUid));
        }
        customOperatorMapper.deleteBySubaccountUid(subaccountUid);
        defaults.deleteByTarget(uid, AkAccountSource.CUSTOM.getValue(), subaccountUid);
        customBindingMapper.deleteById(id);
    }

    /**
     * 读取当前用户的个人存档干员数据
     *
     * <p>只返回已持有（owned=1）的干员：owned=0 的记录仍保留在库中用于记录用户标记，
     * 但不参与读取结果，避免调用方拿到大量未持有条目。</p>
     *
     * @param uid 用户中心 UID
     * @param source 账号列表返回的存档来源，PAT 按存档 UID 读取时传 null
     * @return 个人存档已持有干员列表，无数据时返回空列表
     */
    @Override
    public List<OperatorVO> listCustomOperators(Long uid, String subaccountUid, String source) {
        AkSubaccountUid.validate(uid, subaccountUid);
        AkSubaccountUid.requireMatchingSource(source, customBindingMapper.findSource(uid, subaccountUid));
        List<AkOperatorStateCustom> rows = customOperatorMapper.selectBySubaccountUid(subaccountUid);
        List<OperatorVO> items = new ArrayList<>(rows.size());
        for (AkOperatorStateCustom row : rows) {
            if (!Integer.valueOf(1).equals(row.getOwned())) {
                continue;
            }
            items.add(toCustomOperatorVO(row));
        }
        return items;
    }

    /**
     * 保存当前用户的个人存档干员数据
     *
     * @param uid     用户中心 UID
     * @param subaccountUid 个人存档 UID
     * @param operators 干员列表
     * @return 新增/更新/未变更条数统计，三项之和等于传入记录数
     */
    @Override
    public OperatorSaveResultVO saveCustomOperators(Long uid, String subaccountUid, List<OperatorItemRequest> operators) {
        AkSubaccountUid.validate(uid, subaccountUid);
        List<AkOperatorStateCustom> records = normalizeOperators(operators);
        return saveWithRetry(uid, subaccountUid, records);
    }

    /**
     * 调用写事务执行器保存，遇唯一键冲突或死锁时整事务回滚后重试整个请求
     *
     * @param uid 用户中心 UID
     * @param records 本次提交的个人存档干员记录（已归一化）
     * @return 新增/更新/未变更条数统计
     */
    private OperatorSaveResultVO saveWithRetry(Long uid, String subaccountUid, List<AkOperatorStateCustom> records) {
        for (int attempt = 0; ; attempt++) {
            try {
                return saveExecutor.save(uid, subaccountUid, records);
            } catch (DuplicateKeyException | PessimisticLockingFailureException e) {
                if (attempt >= SAVE_MAX_RETRY) {
                    LogUtil.warn(AkOperatorStateCustomServiceImpl.class,
                            "个人存档干员数据保存冲突重试耗尽, uid={}, attempts={}", uid, attempt + 1, e);
                    throw new BusinessException(ResultCode.OPERATOR_SAVE_CONFLICT);
                }
                LogUtil.info(AkOperatorStateCustomServiceImpl.class,
                        "个人存档干员数据保存冲突，回滚后重试整个请求, uid={}, attempt={}", uid, attempt + 1);
            }
        }
    }

    /**
     * 归一化干员数组：数值字段缺省/null 统一补 0，并拒绝同一请求中的重复干员 ID
     *
     * @param items 客户端提交的干员数组（已通过 Bean Validation 的格式与范围校验）
     * @return 可直接落库的个人存档干员记录列表
     */
    private List<AkOperatorStateCustom> normalizeOperators(List<OperatorItemRequest> items) {
        Set<String> seenIds = new HashSet<>(Math.max(16, items.size() * 2));
        List<AkOperatorStateCustom> result = new ArrayList<>(items.size());
        for (OperatorItemRequest item : items) {
            if (!seenIds.add(item.getId())) {
                throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "同一请求中干员ID重复：" + item.getId());
            }
            result.add(toCustomRecord(item));
        }
        return result;
    }

    /**
     * 将单条个人存档请求转换为落库实体，数值字段 null 归一化为 0
     *
     * @param item 客户端提交的干员记录
     * @return 个人存档落库实体（id 与 updatedAt 由服务端维护）
     */
    private AkOperatorStateCustom toCustomRecord(OperatorItemRequest item) {
        AkOperatorStateCustom record = new AkOperatorStateCustom();
        record.setOperatorId(item.getId());
        record.setOwned(zeroIfNull(item.getOwned()));
        record.setRarity(zeroIfNull(item.getRarity()));
        record.setLevel(zeroIfNull(item.getLevel()));
        record.setEvolvePhase(zeroIfNull(item.getEvolvePhase()));
        record.setMainSkillLevel(zeroIfNull(item.getMainSkillLevel()));
        record.setSkill1(zeroIfNull(item.getSkill1()));
        record.setSkill2(zeroIfNull(item.getSkill2()));
        record.setSkill3(zeroIfNull(item.getSkill3()));
        record.setEquipX(zeroIfNull(item.getEquipX()));
        record.setEquipY(zeroIfNull(item.getEquipY()));
        record.setEquipD(zeroIfNull(item.getEquipD()));
        record.setEquipA(zeroIfNull(item.getEquipA()));
        record.setEquipB(zeroIfNull(item.getEquipB()));
        record.setPotentialRank(zeroIfNull(item.getPotentialRank()));
        return record;
    }

    /**
     * 个人存档实体转视图对象：数据库行 ID 命名为 recordId，数值字段始终返回数字
     *
     * @param row 个人存档干员实体
     * @return 个人存档干员视图对象
     */
    private OperatorVO toCustomOperatorVO(AkOperatorStateCustom row) {
        OperatorVO vo = new OperatorVO();
        vo.setId(row.getOperatorId());
        vo.setRecordId(row.getId());
        vo.setOwned(zeroIfNull(row.getOwned()));
        vo.setRarity(zeroIfNull(row.getRarity()));
        vo.setLevel(zeroIfNull(row.getLevel()));
        vo.setEvolvePhase(zeroIfNull(row.getEvolvePhase()));
        vo.setMainSkillLevel(zeroIfNull(row.getMainSkillLevel()));
        vo.setSkill1(zeroIfNull(row.getSkill1()));
        vo.setSkill2(zeroIfNull(row.getSkill2()));
        vo.setSkill3(zeroIfNull(row.getSkill3()));
        vo.setEquipX(zeroIfNull(row.getEquipX()));
        vo.setEquipY(zeroIfNull(row.getEquipY()));
        vo.setEquipD(zeroIfNull(row.getEquipD()));
        vo.setEquipA(zeroIfNull(row.getEquipA()));
        vo.setEquipB(zeroIfNull(row.getEquipB()));
        vo.setPotentialRank(zeroIfNull(row.getPotentialRank()));
        return vo;
    }

    /**
     * 数值归一化：null 视为 0（与显式传 0 等价，不表示沿用旧值）
     *
     * @param value 原始值
     * @return 非空整数值
     */
    private Integer zeroIfNull(Integer value) {
        return value == null ? 0 : value;
    }
}
