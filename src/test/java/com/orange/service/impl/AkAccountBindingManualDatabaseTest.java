package com.orange.service.impl;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.orange.common.exception.BusinessException;
import com.orange.entity.dto.akoperator.OperatorItemRequest;
import com.orange.entity.dto.akoperator.OperatorStateManualSaveRequest;
import com.orange.entity.po.AkAccountBindingManual;
import com.orange.mapper.ak.AkAccountBindingManualMapper;
import com.orange.mapper.ak.AkDefaultSourceMapper;
import com.orange.mapper.ak.AkOperatorStateManualMapper;
import com.orange.service.AkOperatorStateManualService;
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
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;

class AkAccountBindingManualDatabaseTest {
    private static final long OWNER = 12345L;
    private static final String MAIN = "12345_1";
    private static final String ALT = "12345_9";
    private AnnotationConfigApplicationContext context;
    private AkOperatorStateManualService service;
    private AkAccountBindingManualMapper manualBindingMapper;
    private AkDefaultSourceMapper defaults;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() throws Exception {
        context = new AnnotationConfigApplicationContext(Config.class);
        jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        jdbc.execute("SET MODE MySQL");
        String schema = Files.readString(Path.of("src/main/resources/db/schema-ak.sql"));
        for (String table : List.of("ak_account_binding_manual", "ak_operator_state_manual", "ak_default_source")) {
            int start = schema.indexOf("CREATE TABLE IF NOT EXISTS `" + table + "`");
            int end = schema.indexOf(") ENGINE", start);
            // H2 的 MySQL 模式支持这些列和约束，但不解析索引注释。
            jdbc.execute(schema.substring(start, end + 1).replaceAll(" COMMENT '[^']*'", ""));
        }
        SqlSessionTemplate session = context.getBean(SqlSessionTemplate.class);
        manualBindingMapper = session.getMapper(AkAccountBindingManualMapper.class);
        defaults = session.getMapper(AkDefaultSourceMapper.class);
        service = context.getBean(AkOperatorStateManualService.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void mapsTheFullEntityAndUpdatesItsNullableNote() {
        service.createProfile(OWNER, MAIN, null, null);
        AkAccountBindingManual binding = manualBindingMapper.listByOwner(OWNER).get(0);
        assertThat(binding.getId()).isPositive();
        assertThat(binding.getOwnerUid()).isEqualTo(OWNER);
        assertThat(binding.getSubaccountUid()).isEqualTo(MAIN);
        assertThat(binding.getSource()).isEqualTo("manual");
        assertThat(binding.getNote()).isNull();
        assertThat(binding.getCreateTime()).isNotNull();
        assertThat(binding.getUpdateTime()).isNotNull();

        AkAccountBindingManual update = new AkAccountBindingManual();
        update.setId(binding.getId());
        update.setNote("主号备注");
        assertThat(manualBindingMapper.updateById(update)).isOne();
        assertThat(manualBindingMapper.selectById(binding.getId()).getNote()).isEqualTo("主号备注");
    }

    @ParameterizedTest
    @ValueSource(strings = {"12345_旧档", "12345_99"})
    void canStillAccessExistingProfilesWithLegacySuffixes(String legacyProfile) {
        AkAccountBindingManual binding = new AkAccountBindingManual();
        binding.setOwnerUid(OWNER);
        binding.setSubaccountUid(legacyProfile);
        binding.setSource("manual");
        manualBindingMapper.insert(binding);

        assertThat(service.saveManualOperators(OWNER, request(legacyProfile, 1)).getCreatedCount()).isOne();
        assertThat(service.listManualOperators(OWNER, legacyProfile)).hasSize(1);
        service.deleteProfile(OWNER, legacyProfile);
        assertThat(manualBindingMapper.findId(OWNER, legacyProfile)).isNull();
    }

    @Test
    void savesAndDeletesOnlyTheSelectedProfile() {
        service.createProfile(OWNER, MAIN, "external", "主号备注");
        service.createProfile(OWNER, ALT, null, null);
        assertThat(manualBindingMapper.listByOwner(OWNER))
                .extracting(AkAccountBindingManual::getSubaccountUid, AkAccountBindingManual::getSource,
                        AkAccountBindingManual::getNote)
                .containsExactlyInAnyOrder(tuple(MAIN, "external", "主号备注"), tuple(ALT, "manual", null));
        assertThat(service.saveManualOperators(OWNER, request(MAIN, 1)).getCreatedCount()).isOne();
        assertThat(service.saveManualOperators(OWNER, request(ALT, 2)).getCreatedCount()).isOne();
        assertThat(service.saveManualOperators(OWNER, request(MAIN, 1)).getUnchangedCount()).isOne();
        assertThat(service.saveManualOperators(OWNER, request(MAIN, 3)).getUpdatedCount()).isOne();
        assertThat(service.listManualOperators(OWNER, MAIN).get(0).getLevel()).isEqualTo(3);
        assertThat(service.listManualOperators(OWNER, ALT).get(0).getLevel()).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT subaccount_uid FROM ak_operator_state_manual", String.class))
                .containsExactlyInAnyOrder(MAIN, ALT);
        defaults.upsert(OWNER, "manual", ALT);
        service.deleteProfile(OWNER, MAIN);
        assertThat(defaults.selectByUid(OWNER).getAkUid()).isEqualTo(ALT);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ak_operator_state_manual", Integer.class)).isOne();
        assertThatThrownBy(() -> service.saveManualOperators(OWNER, request(MAIN, 4)))
                .isInstanceOf(BusinessException.class);
        service.deleteProfile(OWNER, ALT);
        assertThat(defaults.selectByUid(OWNER)).isNull();
        assertThat(manualBindingMapper.listByOwner(OWNER)).isEmpty();
    }

    @Test
    void rollsBackInsertWhenUpdatingAnExistingOperatorFails() {
        service.createProfile(OWNER, MAIN, null, null);
        service.saveManualOperators(OWNER, request(MAIN, 1));
        var originalTime = manualBindingMapper.listByOwner(OWNER).get(0).getUpdateTime();
        jdbc.execute("ALTER TABLE ak_operator_state_manual ADD CHECK (level < 10)");
        var request = request(MAIN, 12);
        var extra = new OperatorItemRequest();
        extra.setId("another");
        request.setOperators(List.of(extra, request.getOperators().get(0)));
        assertThatThrownBy(() -> service.saveManualOperators(OWNER, request))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ak_operator_state_manual", Integer.class)).isOne();
        assertThat(service.listManualOperators(OWNER, MAIN).get(0).getLevel()).isOne();
        assertThat(manualBindingMapper.listByOwner(OWNER).get(0).getUpdateTime()).isEqualTo(originalTime);
    }

    @Test
    void concurrentCreatesKeepOneProfile() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        Callable<Boolean> create = () -> {
            start.await();
            try {
                service.createProfile(OWNER, MAIN, null, null);
                return true;
            } catch (BusinessException e) {
                assertThat(e.getMessage()).contains("已存在");
                return false;
            }
        };
        try {
            var first = pool.submit(create);
            var second = pool.submit(create);
            start.countDown();
            assertThat(List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
            assertThat(manualBindingMapper.listByOwner(OWNER)).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    private OperatorStateManualSaveRequest request(String subaccountUid, int level) {
        var operator = new OperatorItemRequest();
        operator.setId("same-operator");
        operator.setOwned(1);
        operator.setLevel(level);
        var request = new OperatorStateManualSaveRequest();
        request.setSubaccountUid(subaccountUid);
        request.setOperators(List.of(operator));
        return request;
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
            configuration.addMapper(AkAccountBindingManualMapper.class);
            configuration.addMapper(AkDefaultSourceMapper.class);
            configuration.addMapper(AkOperatorStateManualMapper.class);
            return new SqlSessionTemplate(factory);
        }

        @Bean AkOperatorStateManualSaveExecutor executor(SqlSessionTemplate session) {
            return new AkOperatorStateManualSaveExecutor(session.getMapper(AkOperatorStateManualMapper.class),
                    session.getMapper(AkAccountBindingManualMapper.class));
        }

        @Bean AkOperatorStateManualService service(SqlSessionTemplate session, AkOperatorStateManualSaveExecutor executor) {
            return new AkOperatorStateManualServiceImpl(session.getMapper(AkOperatorStateManualMapper.class), executor,
                    session.getMapper(AkAccountBindingManualMapper.class), session.getMapper(AkDefaultSourceMapper.class));
        }
    }
}
