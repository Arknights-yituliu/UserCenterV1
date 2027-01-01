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
import com.orange.mapper.ak.AkAccountBindingCustomMapper;
import com.orange.mapper.ak.AkDefaultSourceMapper;
import com.orange.mapper.ak.AkOperatorStateCustomMapper;
import com.orange.service.AkOperatorStateCustomService;
import com.orange.service.PatService;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;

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

    private final PatService patService;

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
                                            StringRedisTemplate stringRedisTemplate, PatService patService) {
        this.patService = patService;
        this.customBindingMapper = customBindingMapper;
        this.defaults = defaults;
        this.customOperatorMapper = customOperatorMapper;
        this.saveExecutor = saveExecutor;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AkProfileCreateResultVO createProfile(Long uid, String subaccountUid, String source, String note) {
        boolean automatic = subaccountUid == null;
        if (automatic) {
            subaccountUid = nextProfileUid(uid);
        }
        AkSubaccountUid.validate(uid, subaccountUid);
        acquireCreateQuota(subaccountUid);
        AkAccountBindingCustom binding = automatic ? null : customBindingMapper.findByOwnerAndSubaccountUid(uid, subaccountUid);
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
                if (automatic) {
                    throw new BusinessException(ResultCode.ILLEGAL_OPERATION, "档案位已被占用，请刷新列表后重试");
                }
                // 另一请求先建档时，重新读取其已提交的存档。
                binding = customBindingMapper.findByOwnerAndSubaccountUid(uid, subaccountUid);
                if (binding == null) {
                    throw e;
                }
            }
        }
        return new AkProfileCreateResultVO(binding.getSubaccountUid(), binding.getSource());
    }

    private String nextProfileUid(Long uid) {
        // 首次创建还没有档案行可锁。按用户串行分配，所有来源共用十个数字档案位。
        if (customBindingMapper.lockOwner(uid) == null) {
            throw new BusinessException(ResultCode.USER_NOT_FOUND);
        }
        var used = new HashSet<String>();
        for (var profile : customBindingMapper.listByOwner(uid)) {
            used.add(profile.getSubaccountUid());
        }
        for (int suffix = 0; suffix < 10; suffix++) {
            String candidate = uid + "_" + suffix;
            if (!used.contains(candidate)) {
                return candidate;
            }
        }
        throw new BusinessException(ResultCode.ILLEGAL_OPERATION, "10 个档案位均已占用，请删除一个档案后再试");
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
        String stored = customBindingMapper.lockSource(uid, subaccountUid);
        if (source != null) AkSubaccountUid.requireMatchingSource(source, stored);
        customOperatorMapper.deleteBySubaccountUid(subaccountUid);
        defaults.deleteByTarget(uid, AkAccountSource.CUSTOM.getValue(), subaccountUid);
        customBindingMapper.deleteById(id);
        patService.revokeAkProfile(uid, subaccountUid, AkAccountSource.customProfileSource(stored));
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
        return AkOperatorConverter.ownedOperators(customOperatorMapper.selectBySubaccountUid(subaccountUid));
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
        List<AkOperatorStateCustom> records = AkOperatorConverter.custom(operators);
        return AkOperatorBatch.retry(() -> "uid=" + uid,
                () -> saveExecutor.save(uid, subaccountUid, records));
    }
}
