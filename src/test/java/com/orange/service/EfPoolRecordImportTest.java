package com.orange.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.util.EfPoolRecordUtil;
import com.orange.common.util.HttpClientUtil;
import com.orange.entity.dto.efpool.EfCharacterPoolRecordResponseDTO;
import com.orange.entity.dto.efpool.EfWeaponPoolRecordResponseDTO;
import com.orange.entity.dto.efpool.EfEndfieldUserInfoDTO;
import com.orange.mapper.ef.EfCharacterPoolRecordMapper;
import com.orange.mapper.ef.EfWeaponPoolRecordMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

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
    void retriesOnlyFailedPagesOnceWithUnchangedParameters() {
        ObjectMapper mapper = new ObjectMapper();
        String empty = """
                {"code":0,"data":{"list":[]}}
                """;
        String charUrl = "char?lang=zh-cn&pool_type=pool&token=a%2Bb&server_id=1&seq_id=15";
        String weaponUrl = "weapon?lang=zh-cn&token=a%2Bb&server_id=1";
        var headers = EfPoolRecordUtil.buildHeaders();
        try (var http = mockStatic(HttpClientUtil.class)) {
            http.when(() -> HttpClientUtil.get(charUrl, headers, true)).thenReturn(null, empty);
            http.when(() -> HttpClientUtil.get(weaponUrl, headers, true)).thenReturn(empty);
            assertThat(EfPoolRecordImport.request("char", "a+b", "pool", "15", mapper,
                    EfCharacterPoolRecordResponseDTO.class).getData().getList()).isEmpty();
            assertThat(EfPoolRecordImport.request("weapon", "a+b", null, null, mapper,
                    EfWeaponPoolRecordResponseDTO.class).getData().getList()).isEmpty();
            http.verify(() -> HttpClientUtil.get(charUrl, headers, true), times(2));
            http.verify(() -> HttpClientUtil.get(weaponUrl, headers, true), times(1));
        }
    }

    @Test
    void retriesHttpErrorEvenIfItsBodyLooksSuccessful() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new AtomicInteger();
        server.createContext("/weapon", exchange -> {
            try (exchange) {
                byte[] body = """
                        {"code":0,"data":{"list":[]}}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(calls.incrementAndGet() == 1 ? 503 : 200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            String api = "http://127.0.0.1:" + server.getAddress().getPort() + "/weapon";
            EfPoolRecordImport.request(api, "test", null, null, new ObjectMapper(), EfWeaponPoolRecordResponseDTO.class);
            assertThat(calls.get()).isEqualTo(2);
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"bad json", "null", "{\"code\":1,\"data\":{\"list\":[]}}", "{\"code\":0,\"data\":{}}"})
    void invalidResponsesFailBothKindsOfImport(String response) {
        var user = new EfEndfieldUserInfoDTO();
        user.setRoleId("role");
        var writer = mock(EfPoolRecordBatchWriter.class);
        var characters = new EfCharacterPoolRecordService(mock(EfCharacterPoolRecordMapper.class),
                Runnable::run, new ObjectMapper(), writer);
        var weapons = new EfWeaponPoolRecordService(mock(EfWeaponPoolRecordMapper.class),
                Runnable::run, new ObjectMapper(), writer);
        try (var http = mockStatic(HttpClientUtil.class)) {
            http.when(() -> HttpClientUtil.get(anyString(), anyMap(), eq(true))).thenReturn(response);
            assertThatThrownBy(() -> characters.saveCharacterPoolRecordAsync(user))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> weapons.saveWeaponPoolRecordAsync(user))
                    .isInstanceOf(IllegalStateException.class);
            http.verify(() -> HttpClientUtil.get(contains("/record/char?"), anyMap(), eq(true)), times(2));
            http.verify(() -> HttpClientUtil.get(contains("/record/weapon?"), anyMap(), eq(true)), times(2));
        }
        verifyNoInteractions(writer);
    }

    @Test
    void failedHistoryPagePreventsWritingFirstPage() {
        var writer = mock(EfPoolRecordBatchWriter.class);
        var service = new EfWeaponPoolRecordService(mock(EfWeaponPoolRecordMapper.class),
                Runnable::run, new ObjectMapper(), writer);
        try (var http = mockStatic(HttpClientUtil.class)) {
            http.when(() -> HttpClientUtil.get(anyString(), anyMap(), eq(true))).thenReturn("""
                    {"code":0,"data":{"list":[{"weaponId":"w","seqId":"3"}]}}
                    """, "{\"code\":1}");
            assertThatThrownBy(() -> service.saveWeaponPoolRecordAsync(new EfEndfieldUserInfoDTO()))
                    .hasRootCauseInstanceOf(IllegalStateException.class);
            http.verify(() -> HttpClientUtil.get(contains("&seq_id=3"), anyMap(), eq(true)), times(2));
        }
        verifyNoInteractions(writer);
    }
}
