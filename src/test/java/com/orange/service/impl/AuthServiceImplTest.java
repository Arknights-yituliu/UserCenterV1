package com.orange.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.config.OAuthDirectProperties;
import com.orange.common.config.UserAccentProperties;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.common.exception.RateLimitedException;
import com.orange.common.util.Result;
import com.orange.common.util.RedisKeyUtil;
import com.orange.entity.dto.SessionInfo;
import com.orange.entity.dto.auth.LoginRequest;
import com.orange.entity.dto.auth.RegisterRequest;
import com.orange.entity.dto.auth.ResetPasswordRequest;
import com.orange.entity.po.UserInfo;
import com.orange.mapper.log.LoginLogMapper;
import com.orange.mapper.oauth.OAuthClientMapper;
import com.orange.mapper.user.UserInfoMapper;
import com.orange.service.EmailCodeService;
import com.orange.service.OAuthTokenService;
import com.orange.service.RevokeService;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.context.request.ServletWebRequest;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 验证 Java 配置中的会话有效期、登录锁定与限流策略在业务调用中生效。 */
@ExtendWith(MockitoExtension.class)
class AuthServiceImplTest {

    private static final String IP = "127.0.0.1";
    private static final String ACCOUNT = "user@example.com";

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private SetOperations<String, String> setOperations;
    @Mock
    private UserInfoMapper userInfoMapper;
    @Mock
    private EmailCodeService emailCodeService;

    private AuthServiceImpl service;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new AuthServiceImpl(userInfoMapper, mock(LoginLogMapper.class), mock(OAuthClientMapper.class),
                emailCodeService, mock(RevokeService.class), mock(OAuthTokenService.class), redisTemplate,
                new ObjectMapper().findAndRegisterModules(), mock(Validator.class), new UserAccentProperties(),
                new OAuthDirectProperties());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "unbound", "blank"})
    void resetEndpointsReportTheSameUnavailableAccount(String scenario) {
        UserInfo user = new UserInfo();
        if ("blank".equals(scenario)) {
            user.setEmail("   ");
        }
        when(userInfoMapper.selectOne(any())).thenReturn("missing".equals(scenario) ? null : user);
        ResetPasswordRequest request = new ResetPasswordRequest();
        request.setAccount(ACCOUNT);

        BusinessException send = assertThrows(BusinessException.class, () -> service.sendResetCode(ACCOUNT, IP));
        BusinessException reset = assertThrows(BusinessException.class, () -> service.resetPassword(request));

        assertEquals(ResultCode.USER_NOT_FOUND.getCode(), send.getCode());
        assertEquals("账号不存在", send.getMessage());
        assertEquals(send.getCode(), reset.getCode());
        assertEquals(send.getMessage(), reset.getMessage());
        verifyNoInteractions(emailCodeService);
        verify(userInfoMapper, never()).updateById(any(UserInfo.class));
    }

    @Test
    void resetUsesBoundEmailAndResetPurpose() {
        UserInfo user = new UserInfo();
        user.setEmail(ACCOUNT);
        when(userInfoMapper.selectOne(any())).thenReturn(user);
        service.sendResetCode("example", IP);
        verify(emailCodeService).sendCode(ACCOUNT, "reset", IP);

        ResetPasswordRequest request = new ResetPasswordRequest();
        request.setAccount("example");
        request.setCode("wrong");
        doThrow(new BusinessException(ResultCode.CODE_ERROR)).when(emailCodeService)
                .verifyCode(ACCOUNT, "reset", "wrong");
        BusinessException error = assertThrows(BusinessException.class, () -> service.resetPassword(request));
        assertEquals(ResultCode.CODE_ERROR.getCode(), error.getCode());
        verify(userInfoMapper, never()).updateById(any(UserInfo.class));
    }

    @Test
    void sessionExpiresAfterNinetyDays() {
        when(redisTemplate.opsForSet()).thenReturn(setOperations);

        String token = service.createSession(9L, "client-1");

        verify(valueOperations).set(eq(RedisKeyUtil.token(token)), anyString(),
                eq(7776000L), eq(TimeUnit.SECONDS));
        verify(setOperations).add(RedisKeyUtil.uidSession(9L), token);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "wrong", "unset"})
    void passwordLoginDoesNotDiscloseAccountState(String scenario) {
        if (!"missing".equals(scenario)) {
            UserInfo user = new UserInfo();
            if ("wrong".equals(scenario)) {
                user.setPassword(new BCryptPasswordEncoder().encode("different"));
            }
            when(userInfoMapper.selectOne(any())).thenReturn(user);
        }
        LoginRequest request = passwordRequest();
        request.setPassword("unused");
        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.login(request, IP, "test", "client-1"));
        Result<Void> response = new GlobalExceptionHandler().handleBusinessException(exception, mock(ServletWebRequest.class));
        assertEquals(20002, response.getCode());
        assertEquals("账号或密码错误", response.getMsg());
        verify(valueOperations).increment(RedisKeyUtil.loginFail(ACCOUNT));
        verifyNoInteractions(emailCodeService, setOperations);
    }

    @Test
    void oneHundredTwentyFirstLoginAttemptIsRejectedBeforeCheckingCredentials() {
        when(valueOperations.increment(RedisKeyUtil.rate("login-ip", IP))).thenReturn(121L);
        when(redisTemplate.getExpire(RedisKeyUtil.rate("login-ip", IP), TimeUnit.MILLISECONDS)).thenReturn(12001L);

        RateLimitedException exception = assertThrows(RateLimitedException.class,
                () -> service.login(passwordRequest(), IP, "test", "client-1"));

        assertEquals(ResultCode.IP_RATE_LIMITED.getCode(), exception.getCode());
        assertEquals(13L, exception.getRetryAfterSeconds());
        verifyNoInteractions(userInfoMapper, emailCodeService);
    }

    @Test
    void oneHundredTwentiethLoginAttemptStillChecksCredentials() {
        when(valueOperations.increment(RedisKeyUtil.rate("login-ip", IP))).thenReturn(120L);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.login(passwordRequest(), IP, "test", "client-1"));

        assertEquals(ResultCode.PASSWORD_ERROR.getCode(), exception.getCode());
        verify(userInfoMapper).selectOne(any());
    }

    @Test
    void firstLoginFailureUsesSeparateRequestAndFailureWindows() {
        when(valueOperations.increment(RedisKeyUtil.rate("login-ip", IP))).thenReturn(1L);
        when(valueOperations.increment(RedisKeyUtil.loginFail(ACCOUNT))).thenReturn(1L);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.login(passwordRequest(), IP, "test", "client-1"));

        assertEquals(ResultCode.PASSWORD_ERROR.getCode(), exception.getCode());
        verify(redisTemplate).expire(RedisKeyUtil.rate("login-ip", IP), 60L, TimeUnit.SECONDS);
        verify(redisTemplate).expire(RedisKeyUtil.loginFail(ACCOUNT), 900L, TimeUnit.SECONDS);
    }

    @Test
    void fifthLoginFailureLocksAccountForThreeMinutes() {
        when(valueOperations.increment(RedisKeyUtil.rate("login-ip", IP))).thenReturn(2L);
        when(valueOperations.increment(RedisKeyUtil.loginFail(ACCOUNT))).thenReturn(5L);

        RateLimitedException exception = assertThrows(RateLimitedException.class,
                () -> service.login(passwordRequest(), IP, "test", "client-1"));

        assertEquals(ResultCode.LOGIN_LOCKED.getCode(), exception.getCode());
        assertEquals(180L, exception.getRetryAfterSeconds());
        verify(valueOperations).set(RedisKeyUtil.loginLock(ACCOUNT), "1", 180L, TimeUnit.SECONDS);
        verify(redisTemplate).delete(RedisKeyUtil.loginFail(ACCOUNT));
    }

    @Test
    void fifthEmailCodeFailureUsesTheSameThreeMinuteAccountLock() {
        when(valueOperations.increment(RedisKeyUtil.rate("login-ip", IP))).thenReturn(1L);
        when(valueOperations.increment(RedisKeyUtil.loginFail(ACCOUNT))).thenReturn(5L);
        doThrow(new BusinessException(ResultCode.CODE_ERROR)).when(emailCodeService).verifyCode(ACCOUNT, "login", "wrong");
        LoginRequest request = new LoginRequest();
        request.setAccountType("email");
        request.setEmail(ACCOUNT);
        request.setVerificationCode("wrong");

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.login(request, IP, "test", "client-1"));

        assertEquals(ResultCode.LOGIN_LOCKED.getCode(), exception.getCode());
        verify(valueOperations).set(RedisKeyUtil.loginLock(ACCOUNT), "1", 180L, TimeUnit.SECONDS);
        verifyNoInteractions(userInfoMapper);
    }

    @Test
    void lockedAccountIsRejectedWithoutCheckingCredentialsOrExtendingLock() {
        when(redisTemplate.hasKey(RedisKeyUtil.loginLock(ACCOUNT))).thenReturn(true);
        when(redisTemplate.getExpire(RedisKeyUtil.loginLock(ACCOUNT), TimeUnit.MILLISECONDS)).thenReturn(17000L);

        RateLimitedException exception = assertThrows(RateLimitedException.class,
                () -> service.login(passwordRequest(), IP, "test", "client-1"));

        assertEquals(ResultCode.LOGIN_LOCKED.getCode(), exception.getCode());
        var response = new GlobalExceptionHandler().handleRateLimited(exception);
        assertEquals(30004, response.getCode());
        assertEquals(17L, response.getData().getRetryAfterSeconds());
        assertEquals("登录失败次数过多，账号已临时锁定", response.getMsg());
        verifyNoInteractions(userInfoMapper, emailCodeService);
        verify(valueOperations, never()).increment(RedisKeyUtil.loginFail(ACCOUNT));
        verify(valueOperations, never()).set(RedisKeyUtil.loginLock(ACCOUNT), "1", 180L, TimeUnit.SECONDS);
    }

    @Test
    void unregisteredEmailCodeLoginIsRejectedWithoutCreatingUserOrSession() {
        LoginRequest request = new LoginRequest();
        request.setAccountType("email");
        request.setEmail(ACCOUNT);
        request.setVerificationCode("123456");

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.login(request, IP, "test", "client-1"));

        assertEquals(ResultCode.USER_NOT_FOUND.getCode(), exception.getCode());
        org.mockito.InOrder checks = org.mockito.Mockito.inOrder(emailCodeService, userInfoMapper);
        checks.verify(emailCodeService).verifyCode(ACCOUNT, "login", "123456");
        checks.verify(userInfoMapper).selectOne(any());
        verify(userInfoMapper, never()).insert(any(UserInfo.class));
        verify(userInfoMapper, never()).updateById(any(UserInfo.class));
        verify(valueOperations, never()).set(anyString(), anyString(), eq(7776000L), eq(TimeUnit.SECONDS));
        verify(valueOperations).increment(RedisKeyUtil.loginFail(ACCOUNT));
    }

    @Test
    void successfulEmailCodeLoginClearsSharedAccountFailures() {
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        UserInfo user = new UserInfo();
        user.setUid(9L);
        user.setStatus(1);
        when(userInfoMapper.selectOne(any())).thenReturn(user);
        LoginRequest request = new LoginRequest();
        request.setAccountType("email");
        request.setEmail(ACCOUNT);
        request.setVerificationCode("123456");

        service.login(request, IP, "test", "client-1");

        verify(redisTemplate).delete(RedisKeyUtil.loginFail(ACCOUNT));
        verify(redisTemplate).delete(RedisKeyUtil.loginLock(ACCOUNT));
        verify(valueOperations, never()).increment(RedisKeyUtil.loginFail(ACCOUNT));
    }

    @Test
    void thirtyFirstRegistrationAttemptFromIpIsRejected() {
        when(valueOperations.increment(RedisKeyUtil.rate("register-ip", IP))).thenReturn(31L);
        RegisterRequest request = new RegisterRequest();
        request.setEmail(ACCOUNT);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.register(request, IP, "client-1"));

        assertEquals(ResultCode.IP_RATE_LIMITED.getCode(), exception.getCode());
        verifyNoInteractions(userInfoMapper, emailCodeService);
    }

    @Test
    void eleventhRegistrationAttemptForEmailIsRejectedWithinFifteenMinutes() {
        when(valueOperations.increment(RedisKeyUtil.rate("register-ip", IP))).thenReturn(1L);
        when(valueOperations.increment(RedisKeyUtil.rate("register-email", ACCOUNT))).thenReturn(11L);
        when(redisTemplate.getExpire(RedisKeyUtil.rate("register-email", ACCOUNT), TimeUnit.MILLISECONDS))
                .thenReturn(629450L);
        RegisterRequest request = new RegisterRequest();
        request.setEmail(ACCOUNT);

        RateLimitedException exception = assertThrows(RateLimitedException.class,
                () -> service.register(request, IP, "client-1"));

        assertEquals(ResultCode.IP_RATE_LIMITED.getCode(), exception.getCode());
        assertEquals(630L, exception.getRetryAfterSeconds());
        verify(redisTemplate).expire(RedisKeyUtil.rate("register-ip", IP), 600L, TimeUnit.SECONDS);
        verifyNoInteractions(userInfoMapper, emailCodeService);
    }

    @ParameterizedTest
    @ValueSource(longs = {1L, 6L, 10L})
    void registrationWithinIpAndEmailLimitsStillChecksEmailCode(long emailCount) {
        when(valueOperations.increment(RedisKeyUtil.rate("register-ip", IP))).thenReturn(30L);
        when(valueOperations.increment(RedisKeyUtil.rate("register-email", ACCOUNT))).thenReturn(emailCount);
        doThrow(new BusinessException(ResultCode.CODE_ERROR)).when(emailCodeService).verifyCode(ACCOUNT, "register", "wrong");
        RegisterRequest request = new RegisterRequest();
        request.setEmail(ACCOUNT);
        request.setVerificationCode("wrong");

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.register(request, IP, "client-1"));

        assertEquals(ResultCode.CODE_ERROR.getCode(), exception.getCode());
        verify(redisTemplate, emailCount == 1L ? times(1) : never())
                .expire(RedisKeyUtil.rate("register-email", ACCOUNT), 900L, TimeUnit.SECONDS);
    }

    @Test
    void loginWithoutClientIdIsRejectedBeforeAnyCredentialCheck() {
        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.login(passwordRequest(), IP, "test", null));

        assertEquals(ResultCode.PARAM_ERROR.getCode(), exception.getCode());
        // 缺头时不消耗 IP 限流额度，也不触达用户表与验证码服务
        verifyNoInteractions(redisTemplate, userInfoMapper, emailCodeService);
    }

    @Test
    void loginWithBlankClientIdIsRejected() {
        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.login(passwordRequest(), IP, "test", "   "));

        assertEquals(ResultCode.PARAM_ERROR.getCode(), exception.getCode());
        verifyNoInteractions(redisTemplate, userInfoMapper, emailCodeService);
    }

    @Test
    void loginWithOverlongClientIdIsRejected() {
        String tooLong = "c".repeat(65);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.login(passwordRequest(), IP, "test", tooLong));

        assertEquals(ResultCode.PARAM_ERROR.getCode(), exception.getCode());
        verifyNoInteractions(redisTemplate, userInfoMapper, emailCodeService);
    }

    @Test
    void registerWithoutClientIdIsRejectedBeforeAnyCredentialCheck() {
        RegisterRequest request = new RegisterRequest();
        request.setEmail(ACCOUNT);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.register(request, IP, null));

        assertEquals(ResultCode.PARAM_ERROR.getCode(), exception.getCode());
        verifyNoInteractions(redisTemplate, userInfoMapper, emailCodeService);
    }

    @Test
    void oauthRegistrationAlsoIssuesOnlyATemporarySession() throws Exception {
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(valueOperations.increment(RedisKeyUtil.rate("register-ip", IP))).thenReturn(1L);
        when(valueOperations.increment(RedisKeyUtil.rate("register-email", ACCOUNT))).thenReturn(1L);
        RegisterRequest request = new RegisterRequest();
        request.setEmail(ACCOUNT);
        request.setUserName("test-user");
        request.setPassword("test-password");
        request.setVerificationCode("123456");
        request.setOauthTemporary(true);
        service.register(request, IP, "client-1");
        ArgumentCaptor<String> sessionJson = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(anyString(), sessionJson.capture(), eq(600L), eq(TimeUnit.SECONDS));
        org.junit.jupiter.api.Assertions.assertTrue(
                new ObjectMapper().readTree(sessionJson.getValue()).get("oauthTemporary").asBoolean());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void loginStoresTrimmedClientIdAndSessionLifetime(boolean temporary) throws Exception {
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        UserInfo user = new UserInfo();
        user.setUid(9L);
        user.setStatus(1);
        when(userInfoMapper.selectOne(any())).thenReturn(user);
        LoginRequest request = new LoginRequest();
        request.setAccountType("email");
        request.setEmail(ACCOUNT);
        request.setVerificationCode("123456");

        request.setOauthTemporary(temporary);
        service.login(request, IP, "test", "  client-1  ");

        ArgumentCaptor<String> sessionJson = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(anyString(), sessionJson.capture(), eq(temporary ? 600L : 7776000L), eq(TimeUnit.SECONDS));
        SessionInfo session = new ObjectMapper().findAndRegisterModules()
                .readValue(sessionJson.getValue(), SessionInfo.class);
        assertEquals("client-1", session.getClientId());
        assertEquals(temporary, session.isOauthTemporary());
    }

    private LoginRequest passwordRequest() {
        LoginRequest request = new LoginRequest();
        request.setAccountType("password");
        request.setEmail(ACCOUNT);
        request.setPassword("password");
        return request;
    }
}
