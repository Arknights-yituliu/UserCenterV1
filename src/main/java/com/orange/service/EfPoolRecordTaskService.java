package com.orange.service;

import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.EfTokenExchangeUtil;
import com.orange.common.util.IdGenerator;
import com.orange.common.util.LogUtil;
import com.orange.common.util.RedisKeyUtil;
import com.orange.common.util.RedisRateLimiter;
import com.orange.common.util.SignUtil;
import com.orange.entity.dto.efpool.EfEndfieldUserInfoDTO;
import com.orange.entity.po.EfAccountBinding;
import com.orange.entity.po.EfCharacterPoolRecord;
import com.orange.entity.vo.efpool.EfPoolRecordIdentityVO;
import com.orange.entity.po.EfWeaponPoolRecord;
import com.orange.entity.vo.efpool.EfPoolRecordAccountVO;
import com.orange.entity.vo.efpool.EfPoolRecordVO;
import com.orange.mapper.ef.EfAccountBindingMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/** 内存中跟踪寻访导入，只有游戏记录和绑定持久化。 */
@Service
public class EfPoolRecordTaskService {

    /** 创建任务限流：同一 hgToken 在窗口内允许的请求次数 */
    private static final long CREATE_TASK_LIMIT = 1L;

    /** 创建任务限流窗口（秒） */
    private static final long CREATE_TASK_WINDOW_SECONDS = 60L;

    private enum State { RUNNING, DONE, FAILED, UNSUPPORTED }
    private record Task(Long owner, State state, String role, long finished) {}
    private final java.util.concurrent.ConcurrentMap<String, Task> tasks = new java.util.concurrent.ConcurrentHashMap<>();
    private final EfIncomeSync income;
    private final EfImportWorkers workers;
    private static final long RETENTION = 30 * 60_000L;

    private static final String RATE_LIMIT_BIZ = "ef-pool-record-task";

    private final EfAccountBindingMapper accountBindingMapper;
    private final EfCharacterPoolRecordService characterPoolRecordService;
    private final EfWeaponPoolRecordService weaponPoolRecordService;
    private final StringRedisTemplate stringRedisTemplate;
    private final IdGenerator idGenerator = IdGenerator.getInstance();

    public EfPoolRecordTaskService(EfImportWorkers workers,
                                   EfAccountBindingMapper accountBindingMapper,
                                   EfCharacterPoolRecordService characterPoolRecordService,
                                   EfWeaponPoolRecordService weaponPoolRecordService,
                                   StringRedisTemplate stringRedisTemplate, EfIncomeSync income) {
        this.income = income;
        this.workers = workers;
        this.accountBindingMapper = accountBindingMapper;
        this.characterPoolRecordService = characterPoolRecordService;
        this.weaponPoolRecordService = weaponPoolRecordService;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public String createTask(String hgToken, Long ownerUid) {
        if (ownerUid == null || ownerUid <= 0) throw new BusinessException(ResultCode.FORBIDDEN);
        if (hgToken == null || hgToken.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "hgToken不能为空");
        }
        String limitKey = RedisKeyUtil.rate(RATE_LIMIT_BIZ, SignUtil.sha256(hgToken));
        boolean acquired;
        try {
            acquired = RedisRateLimiter.tryAcquire(stringRedisTemplate, limitKey,
                    CREATE_TASK_LIMIT, CREATE_TASK_WINDOW_SECONDS);
        } catch (Exception e) {
            LogUtil.error(EfPoolRecordTaskService.class, "创建寻访记录任务限流设施不可用，key=" + limitKey, e);
            throw new BusinessException(ResultCode.RATE_LIMITER_UNAVAILABLE);
        }
        if (!acquired) {
            throw new BusinessException(ResultCode.IP_RATE_LIMITED, "创建任务过于频繁，请稍后再试");
        }

        String id = "task" + idGenerator.nextId();
        income.register(ownerUid, id);
        tasks.put(id, new Task(ownerUid, State.RUNNING, null, 0));
        try {
            workers.execute(() -> run(id, ownerUid, hgToken));
        } catch (java.util.concurrent.RejectedExecutionException ex) {
            tasks.remove(id);
            income.fail(ownerUid, id, "导入线程池已满");
            throw new BusinessException(ResultCode.IP_RATE_LIMITED, "导入繁忙，请稍后再试");
        }
        return id;
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 60000)
    public void expireResults() {
        long cutoff = System.currentTimeMillis() - RETENTION;
        tasks.values().removeIf(task -> task.finished > 0 && task.finished <= cutoff);
    }

    public EfPoolRecordIdentityVO checkTask(String taskId, Long ownerUid) {
        Task task = taskId == null ? null : tasks.get(taskId);
        if (task == null) throw new BusinessException(ResultCode.PARAM_ERROR, "任务不存在或已过期");
        if (!task.owner.equals(ownerUid)) throw new BusinessException(ResultCode.FORBIDDEN);
        switch (task.state) {
            case RUNNING -> throw new BusinessException(ResultCode.ILLEGAL_OPERATION, "任务尚未完成");
            case FAILED -> throw new BusinessException(ResultCode.OUTER_API_INVOKE_ERROR, "寻访记录导入失败，请重新导入");
            case UNSUPPORTED -> throw new BusinessException(ResultCode.PARAM_ERROR, "寻访记录仅支持服务器 1，请切换默认角色后重试");
            default -> {
                EfAccountBinding binding = accountBindingMapper.selectPoolBinding(task.role, EfPoolRecordImport.SERVER_ID, ownerUid);
                return binding == null ? null : new EfPoolRecordIdentityVO(binding.getRoleId(), binding.getNickName());
            }
        }
    }

    public List<EfPoolRecordAccountVO> listImportedAccounts(Long ownerUid) {
        // owner_uid = 0 是旧匿名导入的档案，不对应任何用户；传入非法归属时直接返回空，避免暴露匿名历史
        if (ownerUid == null || ownerUid <= 0) {
            return new ArrayList<>();
        }
        List<EfAccountBinding> bindings = accountBindingMapper.selectPoolBindings(ownerUid, EfPoolRecordImport.SERVER_ID);
        List<EfPoolRecordAccountVO> accounts = new ArrayList<>(bindings.size());
        for (EfAccountBinding binding : bindings) {
            accounts.add(new EfPoolRecordAccountVO(binding.getRoleId(), binding.getNickName(),
                    binding.getUpdateTime(), Integer.valueOf(1).equals(binding.getPlayerDataImported())));
        }
        return accounts;
    }

    /**
     * 按归属用户读取指定角色的干员与武器寻访记录
     *
     * <p>只允许本人导入过寻访的角色，单独的玩家数据绑定不授予读取权限。</p>
     *
     * @param ownerUid 用户中心 UID
     * @param roleId   终末地游戏内角色 UID
     * @return 干员与武器寻访记录
     */
    public EfPoolRecordVO getPoolRecordData(Long ownerUid, String roleId) {
        if (roleId == null || roleId.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "roleId不能为空");
        }
        if (accountBindingMapper.selectPoolBinding(roleId, EfPoolRecordImport.SERVER_ID, ownerUid) == null) {
            throw new BusinessException(ResultCode.FORBIDDEN);
        }
        List<EfCharacterPoolRecord> characterRecords = characterPoolRecordService.listByRoleId(roleId);
        List<EfWeaponPoolRecord> weaponRecords = weaponPoolRecordService.listByRoleId(roleId);
        return new EfPoolRecordVO(characterRecords, weaponRecords);
    }

    private void run(String id, Long ownerUid, String token) {
        EfEndfieldUserInfoDTO verified = null;
        try {
            EfEndfieldUserInfoDTO userInfo = EfTokenExchangeUtil.exchange(token);
            if (userInfo == null) throw new BusinessException(ResultCode.OUTER_API_INVOKE_ERROR);
            String roleId = userInfo.getRoleId();
            // 上游未提供服号时，沿用实际寻访请求的固定服号。明确为其他服时禁止请求与落库。
            String serverId = userInfo.getServerId();
            if (serverId != null && !serverId.isBlank() && !EfPoolRecordImport.SERVER_ID.equals(serverId)) {
                tasks.put(id, new Task(ownerUid, State.UNSUPPORTED, null, System.currentTimeMillis()));
                return;
            }
            verified = userInfo;
            LogUtil.info(EfPoolRecordTaskService.class, "roleId：{} 开始导入干员寻访记录", roleId);
            characterPoolRecordService.saveCharacterPoolRecordAsync(userInfo);
            LogUtil.info(EfPoolRecordTaskService.class, "roleId：{} 开始导入武器寻访记录", roleId);
            weaponPoolRecordService.saveWeaponPoolRecordAsync(userInfo);

            accountBindingMapper.upsertPoolRecordBinding(roleId, EfPoolRecordImport.SERVER_ID,
                    ownerUid, userInfo.getServerType(), userInfo.getServerName(), userInfo.getNickName());
            tasks.put(id, new Task(ownerUid, State.DONE, roleId, System.currentTimeMillis()));
        } catch (Exception e) {
            tasks.put(id, new Task(ownerUid, State.FAILED, null, System.currentTimeMillis()));
            LogUtil.info(EfPoolRecordTaskService.class, "寻访导入失败，任务 {}，异常类型 {}", id, e.getClass().getSimpleName());
        } finally {
            if (verified == null) {
                income.fail(ownerUid, id, tasks.get(id).state == State.UNSUPPORTED ? "不支持该服务器" : "角色验证失败");
            } else {
                income.sync(ownerUid, id, token, verified);
            }
        }
    }
}
