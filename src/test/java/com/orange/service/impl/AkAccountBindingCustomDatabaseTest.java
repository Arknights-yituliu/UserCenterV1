package com.orange.service.impl;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.orange.common.exception.BusinessException;
import com.orange.entity.dto.akoperator.OperatorItemRequest;
import com.orange.entity.po.AkAccountBindingCustom;
import com.orange.entity.vo.akoperator.AkProfileCreateResultVO;
import com.orange.mapper.ak.AkAccountBindingCustomMapper;
import com.orange.mapper.ak.AkDefaultSourceMapper;
import com.orange.mapper.ak.AkOperatorStateCustomMapper;
import com.orange.service.AkOperatorStateCustomService;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;

class AkAccountBindingCustomDatabaseTest {
    private static final long OWNER = 12345L;
    private static final String MAIN = "12345_1";
    private static final String ALT = "12345_9";
    private AnnotationConfigApplicationContext context;
    private AkOperatorStateCustomService service;
    private AkAccountBindingCustomMapper customBindingMapper;
    private AkDefaultSourceMapper defaults;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() throws Exception {
        context = new AnnotationConfigApplicationContext(Config.class);
        jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        jdbc.execute("SET MODE MySQL");
        String schema = Files.readString(Path.of("src/main/resources/db/schema-ak.sql"));
        for (String table : List.of("ak_account_binding_custom", "ak_operator_state_custom", "ak_default_source")) {
            int start = schema.indexOf("CREATE TABLE IF NOT EXISTS `" + table + "`");
            int end = schema.indexOf(") ENGINE", start);
            // H2 的 MySQL 模式支持这些列和约束，但不解析索引注释。
            jdbc.execute(schema.substring(start, end + 1).replaceAll(" COMMENT '[^']*'", ""));
        }
        SqlSessionTemplate session = context.getBean(SqlSessionTemplate.class);
        customBindingMapper = session.getMapper(AkAccountBindingCustomMapper.class);
        defaults = session.getMapper(AkDefaultSourceMapper.class);
        service = context.getBean(AkOperatorStateCustomService.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void mapsTheFullEntityAndUpdatesItsNullableNote() {
        var created = service.createProfile(OWNER, MAIN, null, null);
        assertThat(created).isEqualTo(new AkProfileCreateResultVO(MAIN, "custom"));
        AkAccountBindingCustom binding = customBindingMapper.listByOwner(OWNER).get(0);
        assertThat(binding.getId()).isPositive();
        assertThat(binding.getOwnerUid()).isEqualTo(OWNER);
        assertThat(binding.getSubaccountUid()).isEqualTo(MAIN);
        assertThat(binding.getSource()).isEqualTo("custom");
        assertThat(binding.getNote()).isNull();
        assertThat(binding.getCreateTime()).isNotNull();
        assertThat(binding.getUpdateTime()).isNotNull();

        AkAccountBindingCustom update = new AkAccountBindingCustom();
        update.setId(binding.getId());
        update.setNote("主号备注");
        assertThat(customBindingMapper.updateById(update)).isOne();
        var existing = service.createProfile(OWNER, MAIN, "external", "新的备注");
        assertThat(existing).isEqualTo(created);
        assertThat(customBindingMapper.listByOwner(OWNER)).singleElement().satisfies(row -> {
            assertThat(row.getId()).isEqualTo(binding.getId());
            assertThat(row.getSource()).isEqualTo("custom");
            assertThat(row.getNote()).isEqualTo("主号备注");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"12345_旧档", "12345_99"})
    void canStillAccessExistingProfilesWithLegacySuffixes(String legacyProfile) {
        AkAccountBindingCustom binding = new AkAccountBindingCustom();
        binding.setOwnerUid(OWNER);
        binding.setSubaccountUid(legacyProfile);
        binding.setSource("custom");
        customBindingMapper.insert(binding);

        assertThat(service.createProfile(OWNER, legacyProfile, "external", null))
                .isEqualTo(new AkProfileCreateResultVO(legacyProfile, "custom"));
        assertThat(service.saveCustomOperators(OWNER, legacyProfile, List.of(operator(1))).getCreatedCount()).isOne();
        assertThat(service.listCustomOperators(OWNER, legacyProfile, "custom")).hasSize(1);
        service.deleteProfile(OWNER, legacyProfile);
        assertThat(customBindingMapper.findSource(OWNER, legacyProfile)).isNull();
    }

    @Test
    void protectsSklandSourceWhileKeepingLegacyProfileAccessible() {
        var binding = new AkAccountBindingCustom();
        binding.setOwnerUid(OWNER);
        binding.setSubaccountUid(MAIN);
        binding.setSource("skland");
        customBindingMapper.insert(binding);
        service.saveCustomOperators(OWNER, MAIN, List.of(operator(1)));

        assertThat(service.listCustomOperators(OWNER, MAIN, "custom")).hasSize(1);
        assertThatThrownBy(() -> service.createProfile(OWNER, ALT, "skland", null))
                .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 10002);
        assertThat(customBindingMapper.findSource(OWNER, ALT)).isNull();
    }

    @Test
    void savesAndDeletesOnlyTheSelectedProfile() {
        service.createProfile(OWNER, MAIN, "external", "主号备注");
        service.createProfile(OWNER, ALT, null, null);
        assertThat(customBindingMapper.listByOwner(OWNER))
                .extracting(AkAccountBindingCustom::getSubaccountUid, AkAccountBindingCustom::getSource,
                        AkAccountBindingCustom::getNote)
                .containsExactlyInAnyOrder(tuple(MAIN, "external", "主号备注"), tuple(ALT, "custom", null));
        assertThat(service.saveCustomOperators(OWNER, MAIN, List.of(operator(1))).getCreatedCount()).isOne();
        assertThat(service.saveCustomOperators(OWNER, ALT, List.of(operator(2))).getCreatedCount()).isOne();
        assertThat(service.saveCustomOperators(OWNER, MAIN, List.of(operator(1))).getUnchangedCount()).isOne();
        assertThat(service.saveCustomOperators(OWNER, MAIN, List.of(operator(3))).getUpdatedCount()).isOne();
        assertThat(service.listCustomOperators(OWNER, MAIN, "external").get(0).getLevel()).isEqualTo(3);
        assertThat(service.listCustomOperators(OWNER, MAIN, null).get(0).getLevel()).isEqualTo(3);
        assertThat(service.listCustomOperators(OWNER, ALT, "custom").get(0).getLevel()).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT subaccount_uid FROM ak_operator_state_custom", String.class))
                .containsExactlyInAnyOrder(MAIN, ALT);
        defaults.upsert(OWNER, "custom", ALT);
        service.deleteProfile(OWNER, MAIN);
        assertThat(defaults.selectByUid(OWNER).getAkUid()).isEqualTo(ALT);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ak_operator_state_custom", Integer.class)).isOne();
        assertThatThrownBy(() -> service.saveCustomOperators(OWNER, MAIN, List.of(operator(4))))
                .isInstanceOf(BusinessException.class);
        service.deleteProfile(OWNER, ALT);
        assertThat(defaults.selectByUid(OWNER)).isNull();
        assertThat(customBindingMapper.listByOwner(OWNER)).isEmpty();
    }

    @Test
    void rollsBackInsertWhenUpdatingAnExistingOperatorFails() {
        service.createProfile(OWNER, MAIN, null, null);
        service.saveCustomOperators(OWNER, MAIN, List.of(operator(1)));
        var originalTime = customBindingMapper.listByOwner(OWNER).get(0).getUpdateTime();
        jdbc.execute("ALTER TABLE ak_operator_state_custom ADD CHECK (level < 10)");
        var extra = new OperatorItemRequest();
        extra.setId("another");
        assertThatThrownBy(() -> service.saveCustomOperators(OWNER, MAIN, List.of(extra, operator(12))))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ak_operator_state_custom", Integer.class)).isOne();
        assertThat(service.listCustomOperators(OWNER, MAIN, "custom").get(0).getLevel()).isOne();
        assertThat(customBindingMapper.listByOwner(OWNER).get(0).getUpdateTime()).isEqualTo(originalTime);
    }

    @Test
    void concurrentCreatesKeepOneProfile() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var first = pool.submit(() -> {
                start.await();
                return service.createProfile(OWNER, MAIN, "external_a", null);
            });
            var second = pool.submit(() -> {
                start.await();
                return service.createProfile(OWNER, MAIN, "external_b", null);
            });
            start.countDown();
            var firstResult = first.get(5, TimeUnit.SECONDS);
            var secondResult = second.get(5, TimeUnit.SECONDS);
            assertThat(firstResult.subaccountUid()).isEqualTo(MAIN);
            assertThat(firstResult.source()).isIn("external_a", "external_b");
            assertThat(secondResult).isEqualTo(firstResult);
            assertThat(customBindingMapper.listByOwner(OWNER)).singleElement()
                    .satisfies(row -> assertThat(row.getSource()).isEqualTo(firstResult.source()));
        } finally {
            pool.shutdownNow();
        }
    }

    private OperatorItemRequest operator(int level) {
        var operator = new OperatorItemRequest();
        operator.setId("same-operator");
        operator.setOwned(1);
        operator.setLevel(level);
        return operator;
    }

    @TestConfiguration
    @EnableTransactionManagement
    static class Config {
        @Bean DataSource dataSource() {
            return new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        }

        @Bean PlatformTransactionManager transactions(DataSource source) {
            return new DataSourceTransactionManager(source);
        }

        @Bean SqlSessionTemplate session(DataSource source) throws Exception {
            var bean = new MybatisSqlSessionFactoryBean();
            bean.setDataSource(source);
            SqlSessionFactory factory = bean.getObject();
            var configuration = factory.getConfiguration();
            configuration.addMapper(AkAccountBindingCustomMapper.class);
            configuration.addMapper(AkDefaultSourceMapper.class);
            configuration.addMapper(AkOperatorStateCustomMapper.class);
            return new SqlSessionTemplate(factory);
        }

        @Bean AkOperatorStateCustomSaveExecutor executor(SqlSessionTemplate session) {
            return new AkOperatorStateCustomSaveExecutor(session.getMapper(AkOperatorStateCustomMapper.class),
                    session.getMapper(AkAccountBindingCustomMapper.class));
        }

        @Bean AkOperatorStateCustomService service(SqlSessionTemplate session, AkOperatorStateCustomSaveExecutor executor) {
            return new AkOperatorStateCustomServiceImpl(session.getMapper(AkOperatorStateCustomMapper.class), executor,
                    session.getMapper(AkAccountBindingCustomMapper.class), session.getMapper(AkDefaultSourceMapper.class));
        }
    }
}
