package com.orange.service.impl;

import com.orange.entity.dto.akoperator.OperatorItemRequest;
import com.orange.entity.po.AkOperatorState;
import com.orange.entity.vo.akoperator.OperatorStatisticsVO;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AkOperatorStatisticsTest {
    private static final LocalDateTime RELEASE = LocalDateTime.of(2025, 1, 1, 12, 0);

    @Test
    void onlyOwnedRowsContributeToDistributionsButAllRowsDetermineAccountActivity() {
        AkOperatorStatistics stats = new AkOperatorStatistics();
        stats.accept(row("first", "b", 1, 2, RELEASE.minusDays(1)));
        stats.accept(row("first", "a", 0, 1, RELEASE));
        stats.accept(row("second", "b", 1, 0, RELEASE));
        stats.accept(row("second", "a", 1, 2, RELEASE.minusDays(2)));
        stats.accept(row("third", "a", 0, 1, RELEASE.minusSeconds(1)));

        List<OperatorStatisticsVO> result = stats.summarize(Map.of("b", RELEASE));

        assertThat(stats.accountCount()).isEqualTo(3);
        assertThat(result).extracting(OperatorStatisticsVO::getCharId).containsExactly("a", "b");
        assertThat(result).extracting(OperatorStatisticsVO::getOwn).containsExactly(1L, 2L);
        assertThat(result).extracting(OperatorStatisticsVO::getSampleSize).containsExactly(0L, 2L);
        assertThat(result.get(1).getElite()).containsExactly(Map.entry("0", 1L), Map.entry("2", 1L));
        assertThat(result.get(1).getModB()).containsExactly(Map.entry("0", 2L));
    }

    private AkOperatorState row(String account, String id, int owned, int elite, LocalDateTime updatedAt) {
        OperatorItemRequest item = new OperatorItemRequest();
        item.setId(id);
        item.setOwned(owned);
        item.setEvolvePhase(elite);
        AkOperatorState row = AkOperatorConverter.skland(account, List.of(item)).get(0);
        row.setUpdatedAt(updatedAt);
        return row;
    }
}
