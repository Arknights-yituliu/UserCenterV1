package com.orange.service.impl;

import com.orange.common.enums.AkAccountSource;
import com.orange.mapper.ak.AkAccountBindingMapper;
import com.orange.mapper.ak.AkDefaultSourceMapper;
import com.orange.service.PatService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 森空岛游戏账号解绑写事务执行器
 *
 * <p>独立成 Bean 是为了让 {@code @Transactional} 生效（Spring 自调用不走代理）。
 * 解绑只删除当前用户与该 ak_uid 的绑定关系，以及恰好指向该账号的默认偏好；
 * 干员、物品、皮肤和 player/info 快照按 ak_uid 共享，
 * 解绑不清理这些数据，其他绑定用户与后续重新导入都不受影响。</p>
 *
 * @author UserCenter
 */
@Component
public class AkAccountUnbindExecutor {

    private final PatService patService;

    private final AkAccountBindingMapper bindingMapper;
    private final AkDefaultSourceMapper defaultSourceMapper;

    /**
     * 构造器注入 Mapper
     *
     * @param bindingMapper       绑定关系 Mapper
     * @param defaultSourceMapper 默认数据来源偏好 Mapper
     */
    public AkAccountUnbindExecutor(AkAccountBindingMapper bindingMapper,
                                   AkDefaultSourceMapper defaultSourceMapper, PatService patService) {
        this.patService = patService;
        this.bindingMapper = bindingMapper;
        this.defaultSourceMapper = defaultSourceMapper;
    }

    /**
     * 解除当前用户对某游戏账号的绑定，并清除指向该账号的默认偏好
     *
     * @param uid   用户中心 UID
     * @param akUid 游戏账号 UID
     */
    @Transactional(rollbackFor = Exception.class)
    public void unbind(Long uid, String akUid) {
        if (bindingMapper.deleteBinding(akUid, uid) == 1) {
            patService.revokeAkProfile(uid, akUid, AkAccountSource.SKLAND.getValue());
        }
        defaultSourceMapper.deleteByTarget(uid, AkAccountSource.SKLAND.getValue(), akUid);
    }
}
