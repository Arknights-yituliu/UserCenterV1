package com.orange.service;

import com.orange.entity.dto.efplayer.EfGachaIncomeEntry;
import com.orange.entity.dto.efplayer.EfGachaIncomeSaveRequest;
import com.orange.mapper.ef.EfAccountBindingMapper;
import com.orange.mapper.ef.EfGachaIncomeMapper;
import com.orange.common.exception.BusinessException;
import com.orange.common.enums.ResultCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.time.ZoneOffset;
import java.time.Instant;

/** 同一国服角色的绑定用户共享流水。 */
@Service
public class EfGachaIncomeService {
    private final EfGachaIncomeMapper mapper;
    private final EfAccountBindingMapper bindings;

    public EfGachaIncomeService(EfGachaIncomeMapper mapper, EfAccountBindingMapper bindings) {
        this.mapper = mapper;
        this.bindings = bindings;
    }

    @Transactional
    public int save(long ownerUid, EfGachaIncomeSaveRequest request) {
        String roleId = request.roleId();
        String serverId = request.serverId();
        // 写入期间锁定当前绑定，重复流水由数据库唯一键过滤。
        if (!"1".equals(serverId) || bindings.lockBindingId(roleId, serverId, ownerUid) == null) {
            throw new BusinessException(ResultCode.FORBIDDEN, "当前用户未绑定该角色和服务器");
        }
        int inserted = 0;
        var records = request.records();
        for (int start = 0; start < records.size(); start += 500) {
            inserted += mapper.insertBatch(roleId,
                    records.subList(start, Math.min(start + 500, records.size())));
        }
        return inserted;
    }

    public List<EfGachaIncomeEntry> read(long ownerUid, String roleId, String serverId) {
        long now = System.currentTimeMillis();
        return "1".equals(serverId) ? mapper.read(roleId, ownerUid, startOfWindow(now), now) : List.of();
    }

    public List<String> keys(long ownerUid, String roleId, String serverId) {
        long now = System.currentTimeMillis();
        return "1".equals(serverId) ? mapper.keys(roleId, ownerUid, startOfWindow(now), now) : List.of();
    }

    private static long startOfWindow(long now) {
        ZoneOffset zone = ZoneOffset.ofHours(8);
        return Instant.ofEpochMilli(now).atOffset(zone).toLocalDate().minusDays(89)
                .atStartOfDay().toInstant(zone).toEpochMilli();
    }
}
