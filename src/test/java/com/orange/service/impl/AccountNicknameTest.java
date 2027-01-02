package com.orange.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.context.UserContext;
import com.orange.common.exception.GlobalExceptionHandler;
import com.orange.controller.oauth.OAuthProfileController;
import com.orange.controller.user.AuthController;
import com.orange.controller.user.UserController;
import com.orange.entity.po.UserInfo;
import com.orange.mapper.user.UserInfoMapper;
import com.orange.service.AuthService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AccountNicknameTest {
    private final ObjectMapper json = new ObjectMapper();
    private final UserInfoMapper users = mock(UserInfoMapper.class);
    private final UserInfo user = new UserInfo();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        user.setUid(1L);
        user.setNickname("旧".repeat(64));
        when(users.selectById(1L)).thenReturn(user);
        var service = new UserServiceImpl(users, null, null, null, json);
        mvc = MockMvcBuilders.standaloneSetup(new AuthController(mock(AuthService.class), null),
                        new UserController(service, null, null), new OAuthProfileController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        UserContext.set(1L, "this_land_cloud", "user.profile");
    }

    @AfterEach
    void clear() {
        UserContext.clear();
    }

    private ResultActions submit(String path, Object body) throws Exception {
        return mvc.perform(post(path).header("TCL-Client-Id", "this_land_cloud")
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)));
    }

    @Test
    void registrationAllowsOmissionAndUpTo36ChineseLettersAndDigits() throws Exception {
        var form = new java.util.HashMap<>(Map.of("email", "demo@example.test", "userName", "user_01",
                "password", "demo1234", "verificationCode", "012345"));
        submit("/auth/register", form).andExpect(status().isOk());
        form.put("nickname", "云A1".repeat(12));
        submit("/auth/register", form).andExpect(status().isOk());
        for (String invalid : new String[]{"", "a_b", "云".repeat(37)}) {
            form.put("nickname", invalid);
            submit("/auth/register", form).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(10002));
        }
    }

    @Test
    void bothProfileRoutesAllowUnderscoresButRejectNewNamesOver36() throws Exception {
        for (String path : new String[]{"/user/profile/update", "/oauth2/profile/nickname"}) {
            String nickname = path.startsWith("/user") ? "云_".repeat(18) : "😄".repeat(18);
            submit(path, Map.of("nickname", nickname)).andExpect(status().isOk());
            assertThat(user.getNickname()).isEqualTo(nickname);
            submit(path, Map.of("nickname", nickname + "1")).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(10002));
        }
        submit("/oauth2/profile/nickname", Map.of("nickname", " ")).andExpect(status().isBadRequest());
        verify(users, times(2)).updateById(user);
    }

    @Test
    void changingAvatarNeverRequiresShorteningAnExistingNickname() throws Exception {
        String original = user.getNickname();
        submit("/user/profile/update", Map.of("avatar", "first")).andExpect(status().isOk());
        assertThat(user.getNickname()).isEqualTo(original);
        submit("/user/profile/update", Map.of("nickname", original, "avatar", "second")).andExpect(status().isOk());
        assertThat(user.getAvatar()).isEqualTo("second");
        submit("/user/profile/update", Map.of("nickname", "新".repeat(64), "avatar", "third"))
                .andExpect(status().isBadRequest());
        assertThat(user.getAvatar()).isEqualTo("second");
        assertThat(user.getNickname()).isEqualTo(original);
        verify(users, times(2)).updateById(user);
    }
}
