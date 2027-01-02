package com.orange.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.context.UserContext;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.controller.user.UserController;
import com.orange.entity.po.UserInfo;
import com.orange.mapper.user.UserInfoMapper;
import com.orange.service.EmailCodeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ChangeEmailCodeTest {
    private static final String SEND = "/user/email/send-new-code";
    private final ObjectMapper json = new ObjectMapper();
    private final EmailCodeService codes = mock(EmailCodeService.class);
    private final UserInfo user = new UserInfo();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        user.setEmail("demo1@example.test");
        var users = mock(UserInfoMapper.class);
        when(users.selectById(1L)).thenReturn(user);
        var service = new UserServiceImpl(users, codes, null, null, json);
        mvc = MockMvcBuilders.standaloneSetup(new UserController(service, null, null))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        UserContext.set(1L, "test", null);
    }

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    private ResultActions submit(String path, Map<String, String> body) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .header("X-Real-IP", "192.0.2.1").content(json.writeValueAsBytes(body)));
    }

    @Test
    void sameEmailIsRejectedBeforeSendingOrConsumingCodes() throws Exception {
        for (String email : new String[]{"demo1@example.test", "DEMO1@Example.test"}) {
            submit(SEND, Map.of("email", email)).andExpect(jsonPath("$.code").value(10001));
            submit("/user/email/change", Map.of("newEmail", email, "oldCode", "111111", "newCode", "222222"))
                    .andExpect(jsonPath("$.code").value(10001));
        }
        verifyNoInteractions(codes);
    }

    @Test
    void differentAddressesThatAppearIdenticalWhenMaskedReceiveSeparateCodes() throws Exception {
        submit("/user/email/send-change-code", Map.of()).andExpect(jsonPath("$.code").value(200));
        submit(SEND, Map.of("email", "demo2@example.test")).andExpect(jsonPath("$.code").value(200));
        verify(codes).sendCode("demo1@example.test", "email", "192.0.2.1");
        verify(codes).sendCode("demo2@example.test", "email", "192.0.2.1");
    }

    @Test
    void needsValidAddressBoundAccountAndActiveSession() throws Exception {
        submit(SEND, Map.of("email", "bad")).andExpect(status().isBadRequest());
        user.setEmail(null);
        submit(SEND, Map.of("email", "new@example.test")).andExpect(jsonPath("$.code").value(10001));
        UserContext.clear();
        submit(SEND, Map.of("email", "new@example.test")).andExpect(jsonPath("$.code").value(80001));
        verifyNoInteractions(codes);
    }
}
