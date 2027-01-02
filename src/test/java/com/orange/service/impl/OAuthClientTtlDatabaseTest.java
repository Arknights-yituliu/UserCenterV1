package com.orange.service.impl;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.config.OAuthProperties;
import com.orange.common.context.UserContext;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.common.util.RedisKeyUtil;
import com.orange.controller.user.OAuthClientAdminController;
import com.orange.entity.dto.oauthclient.OAuthClientUpdateRequest;
import com.orange.entity.po.UserInfo;
import com.orange.mapper.oauth.OAuthClientMapper;
import com.orange.mapper.oauth.OAuthClientOriginMapper;
import com.orange.mapper.oauth.OAuthGrantMapper;
import com.orange.mapper.oauth.OAuthUserScopeMapper;
import com.orange.mapper.user.UserInfoMapper;
import com.orange.service.OAuthTokenStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 通过实际 MyBatis 映射回读更新结果，并核对签发时传给 Redis 的两种过期时间。 */
class OAuthClientTtlDatabaseTest {
    private final ObjectMapper json = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);
    private final OAuthProperties defaults = new OAuthProperties("admin@example.com",
            "https://auth.example.com/login", "https://auth.example.com/consent", "");
    private EmbeddedDatabase source;
    private OAuthClientAdminServiceImpl admin;
    private OAuthTokenServiceImpl tokens;
    private ValueOperations<String, String> values;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void prepare() throws Exception {
        source = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        var db = new JdbcTemplate(source);
        db.execute("""
                CREATE TABLE oauth_client (
                  id VARCHAR(64) PRIMARY KEY, owner_uid BIGINT, client_name VARCHAR(128), client_secret VARCHAR(128),
                  auth_methods VARCHAR(64), grant_types VARCHAR(128), redirect_uris VARCHAR(255), scopes VARCHAR(255),
                  require_pkce INT, require_auth_consent INT, owner_enabled INT, admin_approved INT,
                  direct_auth_enabled INT, rotate_refresh_token INT, create_time TIMESTAMP,
                  access_token_ttl BIGINT, refresh_token_ttl BIGINT)
                """);
        db.update("""
                INSERT INTO oauth_client (id, owner_uid, client_name, auth_methods, grant_types, redirect_uris,
                  scopes, owner_enabled, admin_approved, direct_auth_enabled, rotate_refresh_token)
                VALUES ('app',7,'Initial','client_secret_post','authorization_code,refresh_token',
                  'https://example.com/cb','user.read',1,1,1,0)
                """);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        var session = new SqlSessionTemplate(factory.getObject());
        session.getConfiguration().addMapper(OAuthClientMapper.class);
        var clients = session.getMapper(OAuthClientMapper.class);
        var redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.opsForSet()).thenReturn(mock(SetOperations.class));
        admin = new OAuthClientAdminServiceImpl(clients, mock(OAuthClientOriginMapper.class), redis,
                json, mock(ApplicationEventPublisher.class), defaults);
        var users = mock(UserInfoMapper.class);
        when(users.selectById(9L)).thenReturn(new UserInfo());
        tokens = new OAuthTokenServiceImpl(clients, mock(OAuthGrantMapper.class), mock(OAuthUserScopeMapper.class),
                users, redis, json, mock(OAuthTokenStore.class), defaults);
    }

    @AfterEach
    void close() {
        UserContext.clear();
        source.shutdown();
    }

    private void update(String fields) throws Exception {
        var request = json.readValue("""
                {"clientName":"%s","redirectUris":["https://example.com/cb"],"scopes":["user.read"]%s}
                """.formatted(fields.isEmpty() ? "Renamed" : "Configured", fields), OAuthClientUpdateRequest.class);
        admin.updateClient(7L, "app", request);
    }

    private void verifyTtls(Long access, Long refresh) {
        var detail = admin.getClient(7L, "app");
        var listed = admin.listClients(7L).get(0);
        for (var item : java.util.List.of(detail, listed)) {
            assertThat(item.getAccessTokenTtl()).isEqualTo(access);
            assertThat(item.getRefreshTokenTtl()).isEqualTo(refresh);
            assertThat(item.getDefaultAccessTokenTtl()).isEqualTo(defaults.getAccessTokenTtlSeconds());
            assertThat(item.getDefaultRefreshTokenTtl()).isEqualTo(defaults.getRefreshTokenTtlSeconds());
            var fields = json.valueToTree(item);
            assertThat(fields.has("accessTokenTtl")).isTrue();
            assertThat(fields.has("refreshTokenTtl")).isTrue();
        }
        long accessSeconds = access == null ? defaults.getAccessTokenTtlSeconds() : access;
        long refreshSeconds = refresh == null ? defaults.getRefreshTokenTtlSeconds() : refresh;
        var issued = tokens.issueDirectToken("app", 9L);
        assertThat(issued.getExpiresIn()).isEqualTo(accessSeconds);
        verify(values).set(eq(RedisKeyUtil.oauthAccess(issued.getAccessToken())), anyString(),
                eq(accessSeconds), eq(TimeUnit.SECONDS));
        verify(values).set(eq(RedisKeyUtil.oauthRefresh(issued.getRefreshToken())), anyString(),
                eq(refreshSeconds), eq(TimeUnit.SECONDS));
    }

    @Test
    void omittedOrLegacyNullPreservesOverridesAndResetsAreIndependent() throws Exception {
        verifyTtls(null, null);
        update(",\"accessTokenTtl\":120,\"refreshTokenTtl\":900");
        verifyTtls(120L, 900L);
        assertThat(admin.getClient(7L, "app").getClientName()).isEqualTo("Configured");
        update("");
        assertThat(admin.getClient(7L, "app").getClientName()).isEqualTo("Renamed");
        verifyTtls(120L, 900L);
        update(",\"accessTokenTtl\":null,\"refreshTokenTtl\":null,\"resetAccessTokenTtl\":false");
        verifyTtls(120L, 900L);
        update(",\"resetAccessTokenTtl\":true");
        verifyTtls(null, 900L);
        update(",\"accessTokenTtl\":60,\"resetRefreshTokenTtl\":true");
        verifyTtls(60L, null);
        update(",\"resetAccessTokenTtl\":true,\"resetRefreshTokenTtl\":true");
        verifyTtls(null, null);
    }

    @Test
    void httpValidatesMinimumsAndReportsBothDefaultsAndOverrides() throws Exception {
        UserContext.set(7L, "this_land_cloud", null);
        var mvc = MockMvcBuilders.standaloneSetup(new OAuthClientAdminController(admin))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String url = "/user/oauth/client/app";
        String body = """
                {"clientName":"Updated","redirectUris":["https://example.com/cb"],"scopes":["user.read"],
                 "accessTokenTtl":%d,"refreshTokenTtl":%d}
                """;
        for (String invalid : new String[]{body.formatted(59, 300), body.formatted(60, 299)}) {
            mvc.perform(post(url + "/update").contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10002));
        }
        verifyTtls(null, null);
        mvc.perform(post(url + "/update").contentType(MediaType.APPLICATION_JSON).content(body.formatted(60, 300)))
                .andExpect(jsonPath("$.code").value(200));
        mvc.perform(get(url)).andExpect(jsonPath("$.data.accessTokenTtl").value(60))
                .andExpect(jsonPath("$.data.defaultRefreshTokenTtl").value(defaults.getRefreshTokenTtlSeconds()));
        mvc.perform(get("/user/oauth/client/list")).andExpect(jsonPath("$.data[0].refreshTokenTtl").value(300))
                .andExpect(jsonPath("$.data[0].defaultAccessTokenTtl").value(defaults.getAccessTokenTtlSeconds()));
        verifyTtls(60L, 300L);
    }

    @Test
    void contradictorySettingsAreRejectedBeforeAnyColumnsChange() {
        for (String fields : new String[]{",\"accessTokenTtl\":60,\"resetAccessTokenTtl\":true",
                ",\"refreshTokenTtl\":300,\"resetRefreshTokenTtl\":true"}) {
            assertThatThrownBy(() -> update(fields)).hasFieldOrPropertyWithValue("code", 10002);
            assertThat(admin.getClient(7L, "app").getClientName()).isEqualTo("Initial");
        }
        verifyTtls(null, null);
    }
}
