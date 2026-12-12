package com.orange.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.util.EfPoolRecordUtil;
import com.orange.common.util.HttpClientUtil;
import com.orange.entity.dto.efpool.EfCharacterPoolRecordResponseDTO;
import com.orange.entity.dto.efpool.EfWeaponPoolRecordResponseDTO;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;

class EfPoolRecordImportTest {
    @Test
    void pagesAreConsumedInSubmissionOrderEvenWhenTheyFinishOutOfOrder() {
        List<Runnable> tasks = new ArrayList<>();
        EfPoolRecordImport<String> pages = new EfPoolRecordImport<>(tasks::add);
        pages.submit("12", 5, seq -> "one-" + seq);
        pages.submit("6", 5, seq -> "two-" + seq);
        Collections.reverse(tasks);
        tasks.forEach(Runnable::run);

        List<String> results = new ArrayList<>();
        pages.forEachPage(results::add);
        assertThat(results).containsExactly("one-12", "one-7", "two-6");
    }

    @Test
    void firstAndSubsequentPagesRetainTheirOriginalRequestParameters() {
        ObjectMapper mapper = new ObjectMapper();
        try (var http = mockStatic(HttpClientUtil.class)) {
            http.when(() -> HttpClientUtil.get("char?lang=zh-cn&pool_type=pool&token=a%2Bb&server_id=1&seq_id=15",
                    EfPoolRecordUtil.buildHeaders())).thenReturn("{\"code\":0}");
            http.when(() -> HttpClientUtil.get("weapon?lang=zh-cn&token=a%2Bb&server_id=1",
                    EfPoolRecordUtil.buildHeaders())).thenReturn("{\"code\":0}");
            assertThat(EfPoolRecordImport.request("char", "a+b", "pool", "15", mapper,
                    EfCharacterPoolRecordResponseDTO.class).getCode()).isZero();
            assertThat(EfPoolRecordImport.request("weapon", "a+b", null, null, mapper,
                    EfWeaponPoolRecordResponseDTO.class).getCode()).isZero();
        }
    }

    @Test
    void failedBatchDoesNotPreventWritingRemainingRows() {
        List<Integer> starts = new ArrayList<>();
        int submitted = EfPoolRecordImport.writeBatches(IntStream.range(0, 405).boxed().toList(), "测试", batch -> {
            starts.add(batch.get(0));
            if (batch.get(0) == 200) {
                throw new IllegalStateException("模拟第二批失败");
            }
            return batch.size();
        });
        assertThat(starts).containsExactly(0, 200, 400);
        assertThat(submitted).isEqualTo(205);
    }
}
