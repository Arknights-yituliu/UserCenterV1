package com.orange.service.impl;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.context.UserContext;
import com.orange.common.context.PatContext;
import com.orange.entity.dto.pat.PatPayload;
import com.orange.service.PatPrincipal;
import com.orange.common.exception.AkAccountExceptionHandler;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.RedisKeyUtil;
import com.orange.common.util.SignUtil;
import com.orange.controller.oauth.OAuthAkAccountController;
import com.orange.controller.user.AkAccountController;
import com.orange.entity.dto.akoperator.OperatorItemRequest;
import com.orange.entity.po.AkAccountBindingCustom;
import com.orange.entity.vo.akoperator.AkProfileCreateResultVO;
import com.orange.mapper.ak.AkAccountBindingCustomMapper;
import com.orange.mapper.ak.AkAccountBindingMapper;
import com.orange.mapper.ak.AkDefaultSourceMapper;
import com.orange.mapper.ak.AkItemDataMapper;
import com.orange.mapper.ak.AkOperatorStateCustomMapper;
import com.orange.mapper.ak.AkOperatorStateMapper;
import com.orange.mapper.ak.AkPlayerInfoSnapshotMapper;
import com.orange.mapper.ak.AkSkinStateMapper;
import com.orange.service.AkAccountService;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
        for (String table : List.of("ak_account_binding", "ak_account_binding_custom",
                "ak_operator_state_custom", "ak_default_source", "ak_operator_state", "ak_item_data",
                "ak_skin_state", "ak_player_info_snapshot")) {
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
        UserContext.clear();
        PatContext.clear();
        context.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/user/ak-accounts/note/update", "/oauth2/ak-accounts/note/update"})
    void updatesAndClearsNotesForBothSourcesWithoutChangingAccountOrder(String path) throws Exception {
        jdbc.update("INSERT INTO ak_account_binding (ak_uid, owner_uid, note, update_time) VALUES "
                + "('game', ?, NULL, '2025-01-01 00:00:00'), ('game', ?, '其他用户备注', '2025-01-01 00:00:00')",
                OWNER, OWNER + 1);
        service.createProfile(OWNER, MAIN, "third_party", null);
        var originalProfileTime = customBindingMapper.findByOwnerAndSubaccountUid(OWNER, MAIN).getUpdateTime();
        var mvc = accountMvc();
        UserContext.set(OWNER, null, path.startsWith("/oauth2") ? "gama-data.write" : null);

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"akUid":"game","source":"skland","note":"森空岛主号"}
                                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.note").value("森空岛主号"));
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"akUid":"12345_1","source":"third_party","note":"第三方存档"}
                                """))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.akUid").value(MAIN))
                .andExpect(jsonPath("$.data.source").value("third_party"));
        mvc.perform(get("/user/ak-accounts"))
                .andExpect(jsonPath("$.data[0].note").value("第三方存档"))
                .andExpect(jsonPath("$.data[1].note").value("森空岛主号"));

        for (String body : List.of("""
                {"akUid":"game","source":"skland","note":""}
                """, """
                {"akUid":"12345_1","source":"third_party","note":""}
                """)) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.note").hasJsonPath())
                    .andExpect(jsonPath("$.data.note").value(nullValue()));
        }
        mvc.perform(get("/user/ak-accounts"))
                .andExpect(jsonPath("$.data[0].note").value(nullValue()))
                .andExpect(jsonPath("$.data[1].note").value(nullValue()));
        assertThat(customBindingMapper.findByOwnerAndSubaccountUid(OWNER, MAIN).getUpdateTime())
                .isEqualTo(originalProfileTime);
        assertThat(jdbc.queryForObject("SELECT update_time FROM ak_account_binding WHERE owner_uid = ?",
                LocalDateTime.class, OWNER)).isEqualTo(LocalDateTime.of(2025, 1, 1, 0, 0));
        assertThat(jdbc.queryForObject("SELECT note FROM ak_account_binding WHERE owner_uid = ?",
                String.class, OWNER + 1)).isEqualTo("其他用户备注");
    }

    @Test
    void reloadingAfterDeleteKeepsTheOtherSourceAndOtherOwners() throws Exception {
        jdbc.update("INSERT INTO ak_account_binding (ak_uid, owner_uid) VALUES (?, ?), (?, ?)",
                MAIN, OWNER, MAIN, OWNER + 1);
        service.createProfile(OWNER, MAIN, "manual", "个人");
        service.createProfile(OWNER, ALT, "manual", "保留");
        var mvc = accountMvc();
        UserContext.set(OWNER, null, null);
        mvc.perform(get("/user/ak-accounts")).andExpect(jsonPath("$.data.length()").value(3));
        mvc.perform(delete("/user/ak-accounts/profiles").param("akUid", MAIN).param("source", "manual"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/user/ak-accounts"))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[?(@.source == 'skland' && @.akUid == '%s')]", MAIN).isNotEmpty())
                .andExpect(jsonPath("$.data[?(@.source == 'manual' && @.akUid == '%s')]", ALT).isNotEmpty());
        mvc.perform(delete("/user/ak-accounts/profiles").param("akUid", MAIN).param("source", "skland"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/user/ak-accounts"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].akUid").value(ALT))
                .andExpect(jsonPath("$.data[0].note").value("保留"));
        UserContext.set(OWNER + 1, null, null);
        mvc.perform(get("/user/ak-accounts"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].akUid").value(MAIN));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/user/ak-accounts/note/update", "/oauth2/ak-accounts/note/update"})
    void rejectsWrongSourceUnownedAccountAndMissingNote(String path) throws Exception {
        service.createProfile(OWNER, MAIN, "third_party", "原备注");
        jdbc.update("INSERT INTO ak_account_binding (ak_uid, owner_uid) VALUES ('game', ?)", OWNER + 1);
        var mvc = accountMvc();
        UserContext.set(OWNER, null, path.startsWith("/oauth2") ? "gama-data.write" : null);

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"akUid":"12345_1","source":"custom","note":"新备注"}
                                """))
                .andExpect(jsonPath("$.code").value(10002));
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"akUid":"game","source":"skland","note":"新备注"}
                                """))
                .andExpect(jsonPath("$.code").value(80008));
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"akUid":"12345_1","source":"third_party"}
                                """))
                .andExpect(jsonPath("$.code").value(10002));
        assertThat(customBindingMapper.findByOwnerAndSubaccountUid(OWNER, MAIN).getNote()).isEqualTo("原备注");
    }

    private MockMvc accountMvc() {
        var accounts = context.getBean(AkAccountService.class);
        return MockMvcBuilders.standaloneSetup(new AkAccountController(accounts, service),
                        new OAuthAkAccountController(accounts, service))
                .setControllerAdvice(new AkAccountExceptionHandler()).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"skland", "custom"})
    void favorPercentPreservesMissingValuesAndAllowsExplicitZero(String source) throws Exception {
        jdbc.execute("CREATE VIEW user_info AS SELECT " + OWNER + " AS uid");
        UserContext.set(OWNER, null, null);
        var mvc = accountMvc();
        if ("custom".equals(source)) {
            service.createProfile(OWNER, MAIN, source, null);
        }
        String target = "skland".equals(source)
                ? "\"playerInfo\":{\"akUid\":\"" + MAIN + "\"}"
                : "\"subaccountInfo\":{\"subaccountUid\":\"" + MAIN + "\"}";
        String table = "skland".equals(source) ? "ak_operator_state" : "ak_operator_state_custom";
        String body = """
                {"source":"%s",%s,"operators":[
                  {"id":"a","owned":1,"favorPercent":%s},
                  {"id":"b","owned":1},
                  {"id":"c","owned":1,"favorPercent":""}
                ]}""";
        String path = "/user/ak-accounts/operators";
        mvc.perform(post(path + "/save").contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted(source, target, 90)))
                .andExpect(jsonPath("$.data.createdCount").value(3));
        String query = "SELECT favor_percent FROM " + table + " ORDER BY operator_id";
        assertThat(jdbc.queryForList(query, Integer.class)).containsExactly(90, 0, 0);
        mvc.perform(get(path).param("akUid", MAIN).param("source", source))
                .andExpect(jsonPath("$.data.items[0].favorPercent").value(90));

        String missing = body.formatted(source, target, "null");
        for (String request : List.of(missing, body.formatted(source, target, "\"\""),
                missing.replace(",\"favorPercent\":null", ""))) {
            mvc.perform(post(path + "/save").contentType(MediaType.APPLICATION_JSON).content(request))
                    .andExpect(jsonPath("$.data.unchangedCount").value(3));
        }
        mvc.perform(post(path + "/save").contentType(MediaType.APPLICATION_JSON)
                        .content(missing.replace("\"favorPercent\":null", "\"level\":10")))
                .andExpect(jsonPath("$.data.updatedCount").value(1));
        assertThat(jdbc.queryForList(query, Integer.class)).containsExactly(90, 0, 0);
        mvc.perform(post(path + "/save").contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted(source, target, 0).replace("\"id\":\"a\"", "\"id\":\"a\",\"level\":10")))
                .andExpect(jsonPath("$.data.updatedCount").value(1))
                .andExpect(jsonPath("$.data.unchangedCount").value(2));
        assertThat(jdbc.queryForList(query, Integer.class)).containsExactly(0, 0, 0);

        jdbc.update("UPDATE " + table + " SET favor_percent = NULL WHERE operator_id = 'a'");
        mvc.perform(get(path).param("akUid", MAIN).param("source", source))
                .andExpect(jsonPath("$.data.items[0].favorPercent").value(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"custom", "third_party"})
    void customUploadAtLimitCanBeReadBackAndOverflowDoesNotModifyIt(String source) throws Exception {
        service.createProfile(OWNER, MAIN, source, null);
        UserContext.set(OWNER, null, null);
        var mvc = accountMvc();
        String entries = IntStream.range(0, 1000).mapToObj(i -> "{\"id\":\"c" + i + "\",\"owned\":1}")
                .collect(Collectors.joining(","));
        String body = """
                {"source":"%s","subaccountInfo":{"subaccountUid":"%s"},"operators":[%s]}""";
        mvc.perform(post("/user/ak-accounts/operators/save").contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted(source, MAIN, entries)))
                .andExpect(jsonPath("$.data.createdCount").value(1000));
        mvc.perform(post("/user/ak-accounts/operators/save").contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted(source, MAIN, entries + ",{\"id\":\"extra\",\"owned\":1}")))
                .andExpect(jsonPath("$.code").value(10002));
        assertThat(service.listCustomOperators(OWNER, MAIN, source)).hasSize(1000);
    }

    @Test
    void manualImportUpdatesOnlyTheChosenProfileAndPreservesBothIdentities() throws Exception {
        jdbc.execute("CREATE VIEW user_info AS SELECT " + OWNER + " AS uid");
        UserContext.set(OWNER, null, null);
        MockMvc mvc = accountMvc();
        String path = "/user/ak-accounts/operators/save";
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("""
                {"source":"skland","playerInfo":{"akUid":"1001","nickName":"A"},
                 "operators":[{"id":"same-operator","level":12}],"playerData":"original"}"""))
                .andExpect(jsonPath("$.code").value(200));
        service.createProfile(OWNER, MAIN, "custom", "B");
        service.saveCustomOperators(OWNER, MAIN, List.of(operator(1)));
        Map<String, Object> binding = jdbc.queryForMap("SELECT * FROM ak_account_binding");
        Map<String, Object> state = jdbc.queryForMap("SELECT * FROM ak_operator_state");
        Map<String, Object> snapshot = jdbc.queryForMap("SELECT * FROM ak_player_info_snapshot");
        String identity = "SELECT id, owner_uid, subaccount_uid, source, note, create_time FROM ak_account_binding_custom";
        Map<String, Object> profile = jdbc.queryForMap(identity);

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("""
                {"source":"custom","subaccountInfo":{"subaccountUid":"12345_1"},
                 "operators":[{"id":"same-operator","owned":1,"level":12},{"id":"new","owned":1,"level":5}]}"""))
                .andExpect(jsonPath("$.data.updatedCount").value(1))
                .andExpect(jsonPath("$.data.createdCount").value(1));

        assertThat(service.listCustomOperators(OWNER, MAIN, "custom"))
                .extracting(item -> item.getId(), item -> item.getLevel())
                .containsExactlyInAnyOrder(tuple("same-operator", 12), tuple("new", 5));
        assertThat(jdbc.queryForMap(identity)).isEqualTo(profile);
        assertThat(jdbc.queryForMap("SELECT * FROM ak_account_binding")).isEqualTo(binding);
        assertThat(jdbc.queryForMap("SELECT * FROM ak_operator_state")).isEqualTo(state);
        assertThat(jdbc.queryForMap("SELECT * FROM ak_player_info_snapshot")).isEqualTo(snapshot);
    }

    @Test
    void manualImportRejectsForeignAndDeletedTargetsWithoutCreatingOrChangingProfiles() throws Exception {
        service.createProfile(OWNER, MAIN, "custom", "B");
        service.saveCustomOperators(OWNER, MAIN, List.of(operator(1)));
        service.createProfile(OWNER, ALT, "custom", null);
        service.deleteProfile(OWNER, ALT, "custom");
        Map<String, Object> profile = jdbc.queryForMap("SELECT * FROM ak_account_binding_custom");
        Map<String, Object> state = jdbc.queryForMap("SELECT * FROM ak_operator_state_custom");
        MockMvc mvc = accountMvc();
        String path = "/user/ak-accounts/operators/save";
        String body = """
                {"source":"custom","subaccountInfo":{"subaccountUid":"%s"},
                 "operators":[{"id":"same-operator","owned":1,"level":20}]}""";

        UserContext.set(OWNER + 1, null, null);
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body.formatted(MAIN)))
                .andExpect(jsonPath("$.code").value(80008));
        UserContext.set(OWNER, null, null);
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body.formatted(ALT)))
                .andExpect(jsonPath("$.code").value(10002));
        assertThat(jdbc.queryForMap("SELECT * FROM ak_account_binding_custom")).isEqualTo(profile);
        assertThat(jdbc.queryForMap("SELECT * FROM ak_operator_state_custom")).isEqualTo(state);
        assertThat(jdbc.queryForList("SELECT * FROM ak_account_binding")).isEmpty();
    }

    @Test
    void oversizedSkinSetLeavesAllExistingSklandDataIntact() throws Exception {
        jdbc.execute("CREATE VIEW user_info AS SELECT " + OWNER + " AS uid");
        UserContext.set(OWNER, null, null);
        var mvc = accountMvc();
        String body = """
                {"source":"skland","playerInfo":{"akUid":"game"},"operators":[{"id":"%s"}],
                 "items":[{"itemId":"%s","count":2}],"skins":[%s],"playerData":"%s"}""";
        mvc.perform(post("/user/ak-accounts/operators/save").contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted("old", "old", "{\"skinId\":\"old\"}", "old")))
                .andExpect(jsonPath("$.code").value(200));
        String skins = IntStream.range(0, 2001).mapToObj(i -> "{\"skinId\":\"s" + i + "\"}")
                .collect(Collectors.joining(","));
        mvc.perform(post("/user/ak-accounts/operators/save").contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted("new", "new", skins, "new")))
                .andExpect(jsonPath("$.code").value(10002));
        var accounts = context.getBean(AkAccountService.class);
        assertThat(accounts.listOperators(OWNER, "game", "skland").getItems())
                .extracting(item -> item.getId()).containsExactly("old");
        assertThat(accounts.listItems(OWNER, "game").getItems())
                .extracting(item -> item.getItemId()).containsExactly("old");
        assertThat(accounts.listSkins(OWNER, "game").getItems())
                .extracting(item -> item.getSkinId()).containsExactly("old");
        assertThat(jdbc.queryForObject("SELECT player_data FROM ak_player_info_snapshot", String.class))
                .isEqualTo("old");
    }

    @Test
    void sharesCreateLimitAcrossUserAndOAuthForTheSameProfile() throws Exception {
        var redis = context.getBean(StringRedisTemplate.class);
        String key = RedisKeyUtil.rate("ak-profile-create", SignUtil.sha256(MAIN));
        when(redis.opsForValue().setIfAbsent(key, "1", Duration.ofSeconds(10))).thenReturn(true, false, true);
        var accounts = context.getBean(AkAccountService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new AkAccountController(accounts, service),
                        new OAuthAkAccountController(accounts, service))
                .setControllerAdvice(new AkAccountExceptionHandler()).build();
        UserContext.set(OWNER, null, "gama-data.write");
        String createMain = """
                {"subaccountUid":"12345_1","source":"third_party"}
                """;

        mvc.perform(post("/user/ak-accounts/profiles").contentType(MediaType.APPLICATION_JSON).content(createMain))
                .andExpect(jsonPath("$.code").value(200));
        mvc.perform(post("/oauth2/ak-accounts/profiles").contentType(MediaType.APPLICATION_JSON).content(createMain))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(30007))
                .andExpect(jsonPath("$.data.retryAfterSeconds").value(10));
        mvc.perform(post("/oauth2/ak-accounts/profiles").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"subaccountUid":"12345_9"}
                                """))
                .andExpect(jsonPath("$.code").value(200));
        mvc.perform(post("/oauth2/ak-accounts/profiles").contentType(MediaType.APPLICATION_JSON).content(createMain))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.subaccountUid").value(MAIN))
                .andExpect(jsonPath("$.data.source").value("third_party"));
        assertThat(customBindingMapper.listByOwner(OWNER)).hasSize(2);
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
        service.deleteProfile(OWNER, legacyProfile, null);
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
        service.deleteProfile(OWNER, MAIN, "custom");
        assertThat(customBindingMapper.findSource(OWNER, MAIN)).isNull();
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
        assertThatThrownBy(() -> service.deleteProfile(OWNER, MAIN, "custom"))
                .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 10002);
        assertThat(service.listCustomOperators(OWNER, MAIN, "external")).hasSize(1);
        service.deleteProfile(OWNER, MAIN, "external");
        assertThat(defaults.selectByUid(OWNER).getAkUid()).isEqualTo(ALT);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ak_operator_state_custom", Integer.class)).isOne();
        assertThatThrownBy(() -> service.saveCustomOperators(OWNER, MAIN, List.of(operator(4))))
                .isInstanceOf(BusinessException.class);
        service.deleteProfile(OWNER, ALT, null);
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
    void autoAllocationSkipsOccupiedSlotsAndReusesDeletedOnes() {
        jdbc.execute("CREATE TABLE user_info (uid BIGINT PRIMARY KEY)");
        jdbc.update("INSERT INTO user_info VALUES (12345), (12346)");
        service.createProfile(OWNER, MAIN, "third_party", null);
        for (int i = 0; i < 10; i++) {
            if (i == 1) continue;
            var result = service.createProfile(OWNER, null, null, null);
            assertThat(result.subaccountUid()).isEqualTo("12345_" + i);
            assertThat(result.source()).isEqualTo("custom");
        }
        assertThatThrownBy(() -> service.createProfile(OWNER, null, null, null))
                .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 10003);
        assertThat(service.createProfile(12346L, null, null, null).subaccountUid()).isEqualTo("12346_0");
        service.deleteProfile(OWNER, MAIN, "third_party");
        assertThat(service.createProfile(OWNER, null, "external", "备注").subaccountUid()).isEqualTo(MAIN);
        assertThat(customBindingMapper.findByOwnerAndSubaccountUid(OWNER, MAIN).getNote()).isEqualTo("备注");
    }

    @Test
    void concurrentAutoCreatesUseDifferentSlots() throws Exception {
        jdbc.execute("CREATE TABLE user_info (uid BIGINT PRIMARY KEY)");
        jdbc.update("INSERT INTO user_info VALUES (?)", OWNER);
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var futures = IntStream.range(0, 2).mapToObj(i -> pool.submit(() -> {
                start.await();
                return service.createProfile(OWNER, null, null, null).subaccountUid();
            })).toList();
            start.countDown();
            assertThat(List.of(futures.get(0).get(5, TimeUnit.SECONDS), futures.get(1).get(5, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("12345_0", "12345_1");
        } finally {
            pool.shutdownNow();
        }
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

    @Test
    void unassignedPatChoosesLatestAcrossSourcesIgnoringPinnedDefault() {
        var accounts = context.getBean(AkAccountService.class);
        useProfile(null, null, () -> true);
        assertThat(accounts.listBoundAccounts(OWNER)).isEmpty();
        assertThatThrownBy(() -> accounts.listOperators(OWNER, null, null))
                .hasFieldOrPropertyWithValue("code", 10002);
        PatContext.clear();
        service.createProfile(OWNER, MAIN, "manual", null);
        service.saveCustomOperators(OWNER, MAIN, List.of(operator(1)));
        jdbc.update("UPDATE ak_account_binding_custom SET update_time='2026-02-01 00:00:00'");
        jdbc.update("INSERT INTO ak_account_binding (ak_uid,owner_uid,update_time) VALUES "
                + "('game',?,'2026-01-01 00:00:00'),('other',?,'2026-12-01 00:00:00')", OWNER, OWNER + 1);
        defaults.upsert(OWNER, "skland", "game");
        assertThat(accounts.listBoundAccounts(OWNER).get(0).getAkUid()).isEqualTo("game");
        useProfile(null, null, () -> true);
        assertThat(accounts.listBoundAccounts(OWNER)).hasSize(1);
        assertThat(accounts.listBoundAccounts(OWNER).get(0).getSource()).isEqualTo("manual");
        assertThat(accounts.listOperators(OWNER, null, null).getAkUid()).isEqualTo(MAIN);
        assertThat(accounts.listOperators(OWNER, MAIN, "manual").getItems()).hasSize(1);
        assertThatThrownBy(() -> accounts.listOperators(OWNER, MAIN, "skland"))
                .hasFieldOrPropertyWithValue("code", 90020);
        assertThatThrownBy(() -> accounts.listOperators(OWNER, "game", "skland"))
                .hasFieldOrPropertyWithValue("code", 90020);
        jdbc.update("UPDATE ak_account_binding SET update_time='2026-03-01 00:00:00' WHERE owner_uid=?", OWNER);
        assertThat(accounts.listBoundAccounts(OWNER).get(0).getAkUid()).isEqualTo("game");
        assertThat(accounts.listOperators(OWNER, null, null).getAkUid()).isEqualTo("game");
        assertThatThrownBy(() -> accounts.listOperators(OWNER, MAIN, "manual"))
                .hasFieldOrPropertyWithValue("code", 90020);
        useProfile(null, null, () -> false);
        assertThatThrownBy(() -> accounts.listBoundAccounts(OWNER)).hasFieldOrPropertyWithValue("code", 90020);
        assertThatThrownBy(() -> accounts.listOperators(OWNER, null, null)).hasFieldOrPropertyWithValue("code", 90020);
    }

    private void useProfile(String uid, String source, java.util.function.BooleanSupplier active) {
        var payload = new PatPayload();
        payload.setGameCode("Arknights");
        payload.setGameUid(uid);
        payload.setSource(source);
        PatContext.set(new PatPrincipal(OWNER, "app", "gama-data.read,gama-data.write", payload, true, active));
    }

    @Test
    void oldProfileCannotReadOrWriteAfterRecreatingTheSameManualUid() {
        var accounts = context.getBean(AkAccountService.class);
        service.createProfile(OWNER, MAIN, "manual", null);
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        useProfile(MAIN, "manual", active::get);
        service.saveCustomOperators(OWNER, MAIN, List.of(operator(1)));
        assertThat(accounts.listOperators(OWNER, MAIN, "manual").getAkUid()).isEqualTo(MAIN);
        service.deleteProfile(OWNER, MAIN, "manual");
        active.set(false);
        service.createProfile(OWNER, MAIN, "manual", null);
        assertThatThrownBy(() -> accounts.listBoundAccounts(OWNER)).hasFieldOrPropertyWithValue("code", 90020);
        assertThatThrownBy(() -> accounts.listOperators(OWNER, MAIN, "manual"))
                .hasFieldOrPropertyWithValue("code", 90020);
        assertThatThrownBy(() -> service.saveCustomOperators(OWNER, MAIN, List.of(operator(2))))
                .hasFieldOrPropertyWithValue("code", 90020);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ak_operator_state_custom", Integer.class)).isZero();
    }

    @Test
    void staleSklandWriteCannotRebindOrWriteToReplacementAccount() {
        var executor = context.getBean(AkOperatorSaveExecutor.class);
        useProfile("game", "skland", () -> true);
        assertThatThrownBy(() -> executor.save("game", OWNER, List.of(), null, null, null, null, null, null))
                .hasFieldOrPropertyWithValue("code", 90020);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ak_account_binding", Integer.class)).isZero();
        useProfile("game", "skland", () -> false);
        jdbc.update("INSERT INTO ak_account_binding (id, ak_uid, owner_uid) VALUES (43, 'game', ?)", OWNER);
        assertThatThrownBy(() -> executor.save("game", OWNER, List.of(), null, null, null, null, null, null))
                .hasFieldOrPropertyWithValue("code", 90020);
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
            configuration.addMapper(AkAccountBindingMapper.class);
            configuration.addMapper(AkAccountBindingCustomMapper.class);
            configuration.addMapper(AkDefaultSourceMapper.class);
            configuration.addMapper(AkOperatorStateCustomMapper.class);
            configuration.addMapper(AkOperatorStateMapper.class);
            configuration.addMapper(AkItemDataMapper.class);
            configuration.addMapper(AkSkinStateMapper.class);
            configuration.addMapper(AkPlayerInfoSnapshotMapper.class);
            return new SqlSessionTemplate(factory);
        }

        @Bean AkOperatorStateCustomSaveExecutor executor(SqlSessionTemplate session) {
            return new AkOperatorStateCustomSaveExecutor(session.getMapper(AkOperatorStateCustomMapper.class),
                    session.getMapper(AkAccountBindingCustomMapper.class));
        }

        @Bean StringRedisTemplate redis() {
            var redis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
            when(redis.opsForValue().setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);
            return redis;
        }

        @Bean AkOperatorStateCustomService service(SqlSessionTemplate session, AkOperatorStateCustomSaveExecutor executor,
                                                   StringRedisTemplate redis) {
            return new AkOperatorStateCustomServiceImpl(session.getMapper(AkOperatorStateCustomMapper.class), executor,
                    session.getMapper(AkAccountBindingCustomMapper.class), session.getMapper(AkDefaultSourceMapper.class),
                    redis, org.mockito.Mockito.mock(com.orange.service.PatService.class));
        }

        @Bean AkOperatorSaveExecutor sklandExecutor(SqlSessionTemplate session) {
            return new AkOperatorSaveExecutor(session.getMapper(AkAccountBindingMapper.class),
                    session.getMapper(AkOperatorStateMapper.class), session.getMapper(AkItemDataMapper.class),
                    session.getMapper(AkSkinStateMapper.class), session.getMapper(AkPlayerInfoSnapshotMapper.class));
        }

        @Bean AkAccountUnbindExecutor unbindExecutor(SqlSessionTemplate session) {
            return new AkAccountUnbindExecutor(session.getMapper(AkAccountBindingMapper.class),
                    session.getMapper(AkDefaultSourceMapper.class), org.mockito.Mockito.mock(com.orange.service.PatService.class));
        }

        @Bean AkAccountService accounts(SqlSessionTemplate session, AkOperatorStateCustomService customService,
                                        AkOperatorSaveExecutor executor, AkAccountUnbindExecutor unbindExecutor,
                                        StringRedisTemplate redis) {
            return new AkAccountServiceImpl(session.getMapper(AkAccountBindingMapper.class),
                    session.getMapper(AkDefaultSourceMapper.class), session.getMapper(AkOperatorStateMapper.class),
                    session.getMapper(AkItemDataMapper.class), session.getMapper(AkSkinStateMapper.class),
                    session.getMapper(AkAccountBindingCustomMapper.class), customService, executor, unbindExecutor, redis,
                    new ObjectMapper());
        }
    }
}
