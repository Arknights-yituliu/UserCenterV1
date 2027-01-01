package com.orange.service.impl;

import com.orange.common.enums.AkAccountSource;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.PatGameTarget;
import com.orange.entity.dto.pat.PatPayload;
import com.orange.mapper.ak.AkAccountBindingCustomMapper;
import com.orange.mapper.ak.AkAccountBindingMapper;
import com.orange.mapper.ef.EfAccountBindingMapper;
import org.springframework.stereotype.Component;

/** 游戏令牌只能为本人已有的档案签发。事务内先锁绑定，再锁用户，与终末地删除顺序一致。 */
@Component
public record PatProfileVerifier(AkAccountBindingMapper ak, AkAccountBindingCustomMapper custom,
                                 EfAccountBindingMapper ef) {
    public void requireOwned(Long uid, PatPayload payload) {
        String gameUid = payload.getGameUid().trim();
        Long bindingId;
        if (PatGameTarget.EF.equals(payload.getGameCode())) {
            bindingId = ef.lockBindingId(gameUid, payload.getServerId().trim(), uid);
        } else if (AkAccountSource.SKLAND.matches(payload.getSource())) {
            bindingId = ak.lockBindingId(gameUid, uid);
        } else {
            String stored = custom.lockSource(uid, gameUid);
            bindingId = stored != null && payload.getSource().equals(AkAccountSource.customProfileSource(stored))
                    ? custom.lockId(uid, gameUid) : null;
        }
        if (bindingId == null || bindingId <= 0) {
            throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "请选择本人已有的游戏档案");
        }
    }
}
