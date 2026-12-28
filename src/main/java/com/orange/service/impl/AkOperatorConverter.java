package com.orange.service.impl;

import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.entity.dto.akoperator.OperatorItemRequest;
import com.orange.entity.po.AkOperatorProgress;
import com.orange.entity.po.AkOperatorState;
import com.orange.entity.po.AkOperatorStateCustom;
import com.orange.entity.vo.akoperator.OperatorVO;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/** 两种存档共用的干员输入归一化和输出映射，保留来源各自的持有默认值。 */
final class AkOperatorConverter {
    private AkOperatorConverter() {}

    static List<AkOperatorState> skland(String akUid, List<OperatorItemRequest> items) {
        return normalize(items, 1, () -> {
            AkOperatorState row = new AkOperatorState();
            row.setAkUid(akUid);
            return row;
        });
    }

    static List<AkOperatorStateCustom> custom(List<OperatorItemRequest> items) {
        return normalize(items, 0, AkOperatorStateCustom::new);
    }

    private static <T extends AkOperatorProgress> List<T> normalize(
            List<OperatorItemRequest> items, int defaultOwned, Supplier<T> factory) {
        Set<String> seenIds = new HashSet<>(Math.max(16, items.size() * 2));
        List<T> result = new ArrayList<>(items.size());
        for (OperatorItemRequest item : items) {
            if (!seenIds.add(item.getId())) {
                throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "同一请求中干员ID重复：" + item.getId());
            }
            T record = factory.get();
            record.setOperatorId(item.getId());
            record.setOwned(item.getOwned() == null ? defaultOwned : item.getOwned());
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
            record.setFavorPercent(zeroIfNull(item.getFavorPercent()));
            result.add(record);
        }
        return result;
    }

    static List<OperatorVO> ownedOperators(List<? extends AkOperatorProgress> rows) {
        List<OperatorVO> items = new ArrayList<>(rows.size());
        for (AkOperatorProgress row : rows) {
            if (Integer.valueOf(1).equals(row.getOwned())) {
                items.add(toOperatorVO(row));
            }
        }
        return items;
    }

    private static OperatorVO toOperatorVO(AkOperatorProgress row) {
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
        vo.setFavorPercent(zeroIfNull(row.getFavorPercent()));
        return vo;
    }

    private static int zeroIfNull(Integer value) {
        return value == null ? 0 : value;
    }
}
