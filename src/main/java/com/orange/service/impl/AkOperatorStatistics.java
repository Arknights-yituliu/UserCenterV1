package com.orange.service.impl;

import com.orange.common.util.LogUtil;
import com.orange.entity.po.AkOperatorState;
import com.orange.entity.vo.akoperator.OperatorStatisticsVO;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 单次扫描的内存统计。只保存每个账号的最新时间和每个干员的属性分布。 */
final class AkOperatorStatistics {
    private final Map<String, LocalDateTime> latestUpdates = new HashMap<>();
    private final Map<String, Aggregate> operators = new HashMap<>();

    int operatorCount() {
        return operators.size();
    }

    int accountCount() {
        return latestUpdates.size();
    }

    void accept(AkOperatorState row) {
        // 样本时间使用账号下所有记录，分布只计算已持有的干员。
        latestUpdates.merge(row.getAkUid(), row.getUpdatedAt(),
                (existing, candidate) -> candidate.isAfter(existing) ? candidate : existing);
        if (Integer.valueOf(1).equals(row.getOwned())) {
            operators.computeIfAbsent(row.getOperatorId(), id -> new Aggregate()).accept(row);
        }
    }

    List<OperatorStatisticsVO> summarize(Map<String, LocalDateTime> releaseTimes) {
        long[] times = latestUpdates.values().stream().mapToLong(AkOperatorStatistics::toEpochMilli).sorted().toArray();
        List<OperatorStatisticsVO> result = new ArrayList<>(operators.size());
        int unknownReleaseCount = 0;
        // 扫描阶段使用哈希查找，只在输出时按干员编码排序一次。
        for (String id : operators.keySet().stream().sorted().toList()) {
            OperatorStatisticsVO vo = operators.get(id).toVO(id);
            LocalDateTime release = releaseTimes.get(id);
            if (release == null) {
                unknownReleaseCount++;
                vo.setSampleSize(0L);
            } else {
                vo.setSampleSize(times.length - lowerBound(times, toEpochMilli(release)));
            }
            result.add(vo);
        }
        if (unknownReleaseCount > 0) {
            LogUtil.warn(AkOperatorStatistics.class, "有 {} 个干员未匹配到实装时间，其 sampleSize 记为 0", unknownReleaseCount);
        }
        return result;
    }

    /** 找到第一个不早于实装时间的账号，包含与实装时间相等的全部样本。 */
    private static int lowerBound(long[] sortedValues, long target) {
        int low = 0;
        int high = sortedValues.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (sortedValues[mid] < target) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    private static long toEpochMilli(LocalDateTime dateTime) {
        return dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private static final class Aggregate {
        private long own;
        private final Histogram elite = new Histogram();
        private final Histogram skill1 = new Histogram();
        private final Histogram skill2 = new Histogram();
        private final Histogram skill3 = new Histogram();
        private final Histogram modA = new Histogram();
        private final Histogram modX = new Histogram();
        private final Histogram modY = new Histogram();
        private final Histogram modD = new Histogram();
        private final Histogram modB = new Histogram();

        void accept(AkOperatorState row) {
            own++;
            elite.increment(row.getEvolvePhase());
            skill1.increment(row.getSkill1());
            skill2.increment(row.getSkill2());
            skill3.increment(row.getSkill3());
            modA.increment(row.getEquipA());
            modX.increment(row.getEquipX());
            modY.increment(row.getEquipY());
            modD.increment(row.getEquipD());
            modB.increment(row.getEquipB());
        }

        OperatorStatisticsVO toVO(String id) {
            OperatorStatisticsVO vo = new OperatorStatisticsVO();
            vo.setCharId(id);
            vo.setOwn(own);
            vo.setElite(elite.distribution(id, "elite", own));
            vo.setSkill1(skill1.distribution(id, "skill1", own));
            vo.setSkill2(skill2.distribution(id, "skill2", own));
            vo.setSkill3(skill3.distribution(id, "skill3", own));
            vo.setModA(modA.distribution(id, "modA", own));
            vo.setModX(modX.distribution(id, "modX", own));
            vo.setModY(modY.distribution(id, "modY", own));
            vo.setModD(modD.distribution(id, "modD", own));
            vo.setModB(modB.distribution(id, "modB", own));
            return vo;
        }
    }

    /** 属性值为非负整数，用数组计数以避免每行反复装箱。 */
    private static final class Histogram {
        private long[] counts = new long[0];

        void increment(int value) {
            if (value >= counts.length) {
                counts = Arrays.copyOf(counts, value + 1);
            }
            counts[value]++;
        }

        Map<String, Long> distribution(String id, String dimension, long own) {
            Map<String, Long> result = new LinkedHashMap<>(counts.length);
            long sum = 0L;
            for (int i = 0; i < counts.length; i++) {
                if (counts[i] > 0) {
                    result.put(String.valueOf(i), counts[i]);
                    sum += counts[i];
                }
            }
            if (sum != own) {
                throw new IllegalStateException(String.format("干员 %s 的 %s 分布之和 %d 与记录总数 %d 不一致",
                        id, dimension, sum, own));
            }
            return result;
        }
    }
}
