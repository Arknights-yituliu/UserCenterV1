package com.orange.service;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.util.HttpClientUtil;
import com.orange.entity.dto.efpool.EfEndfieldUserInfoDTO;
import com.orange.entity.po.EfCharacterPoolRecord;
import com.orange.mapper.ef.EfCharacterPoolRecordMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;

class EfPoolRecordDatabaseTest {
    @EnableTransactionManagement
    static class Config {}

    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private EfPoolRecordBatchWriter writer;
    private EfCharacterPoolRecordMapper mapper;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() throws Exception {
        var db = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        context.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(db));
        context.register(Config.class, EfPoolRecordBatchWriter.class);
        context.refresh();
        writer = context.getBean(EfPoolRecordBatchWriter.class);
        jdbc = new JdbcTemplate(db);
        jdbc.execute("SET MODE MySQL");
        jdbc.execute("CREATE DOMAIN IF NOT EXISTS UNSIGNED AS BIGINT");
        String schema = Files.readString(Path.of("src/main/resources/db/schema-ef.sql"));
        int start = schema.indexOf("CREATE TABLE IF NOT EXISTS `ef_character_pool_record`");
        int end = schema.indexOf(") ENGINE", start);
        jdbc.execute(schema.substring(start, end + 1).replaceAll(" COMMENT '[^']*'", ""));
        var factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(db);
        var factory = factoryBean.getObject();
        factory.getConfiguration().addMapper(EfCharacterPoolRecordMapper.class);
        mapper = new SqlSessionTemplate(factory).getMapper(EfCharacterPoolRecordMapper.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
        jdbc.execute("SHUTDOWN");
    }

    @Test
    void missingGiftFieldsUseDefaultsAndIncompleteReimportPreservesKnownRarity() {
        var service = new EfCharacterPoolRecordService(mapper, Runnable::run, new ObjectMapper(), writer);
        var user = new EfEndfieldUserInfoDTO();
        user.setRoleId("role");
        user.setU8Token("test");
        String page = """
                {"code":0,"data":{"list":[
                  {"poolId":"p","poolName":"特许寻访","kind":"gift_intel_book","gachaTs":"2","seqId":"2"},
                  {"poolId":"p","poolName":"特许寻访","charId":"hero","charName":"干员","rarity":6,
                   "isFree":true,"isNew":true,"gachaTs":"1","seqId":"1"}
                ]}}
                """;
        try (var http = mockStatic(HttpClientUtil.class)) {
            http.when(() -> HttpClientUtil.get(anyString(), anyMap(), eq(true))).thenReturn("""
                    {"code":0,"data":{"list":[]}}
                    """);
            http.when(() -> HttpClientUtil.get(contains("_Special&"), anyMap(), eq(true)))
                    .thenReturn(page, page.replace("\"rarity\":6", "\"rarity\":null"));
            http.when(() -> HttpClientUtil.get(contains("&seq_id="), anyMap(), eq(true))).thenReturn("""
                    {"code":0,"data":{"list":[]}}
                    """);
            service.saveCharacterPoolRecordAsync(user);
            service.saveCharacterPoolRecordAsync(user);
        }

        assertThat(service.listByRoleId("role")).hasSize(2)
                .extracting(EfCharacterPoolRecord::getCharId, EfCharacterPoolRecord::getRarity,
                        EfCharacterPoolRecord::getIsFree, EfCharacterPoolRecord::getIsNew)
                .containsExactlyInAnyOrder(
                        tuple("gift_intel_book", 0, false, false),
                        tuple("hero", 6, true, true));
    }

    @Test
    void secondBatchFailureRollsBackFirstBatchAndRetryWritesAllRows() {
        var rows = IntStream.rangeClosed(1, 405).mapToObj(i -> new EfCharacterPoolRecord(
                (long) i, "role", "p", "卡池", "hero", "干员", 6, false, true,
                "1", String.valueOf(406 - i), "zh-cn", "pool", "1")).toList();
        rows.get(200).setSeqId(null);
        List<Integer> sizes = new ArrayList<>();
        assertThatThrownBy(() -> writer.writeBatches(rows, "干员", batch -> {
            sizes.add(batch.size());
            return mapper.batchUpsert(batch);
        })).isInstanceOf(IllegalStateException.class).hasMessageContaining("200-400");
        assertThat(sizes).containsExactly(200, 200);
        assertThat(mapper.getMaxSeqIdNumberByPoolType("role", "pool")).isNull();

        rows.get(200).setSeqId("205");
        assertThat(writer.writeBatches(rows, "干员", mapper::batchUpsert)).isEqualTo(405);
        assertThat(mapper.selectCount(null)).isEqualTo(405L);
    }
}
