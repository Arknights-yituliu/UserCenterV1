package com.orange.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.HttpClientUtil;
import com.orange.entity.po.EfAccountBinding;
import com.orange.entity.po.EfPlayerPoolRecordTask;
import com.orange.mapper.ef.EfAccountBindingMapper;
import com.orange.mapper.ef.EfPoolRecordTaskMapper;
import org.junit.jupiter.api.Test;

import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.endsWith;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EfPoolRecordTaskServiceTest {
    private final EfPoolRecordTaskMapper tasks = mock(EfPoolRecordTaskMapper.class);
    private final EfAccountBindingMapper bindings = mock(EfAccountBindingMapper.class);
    private final EfCharacterPoolRecordService characters = mock(EfCharacterPoolRecordService.class);
    private final EfWeaponPoolRecordService weapons = mock(EfWeaponPoolRecordService.class);
    private final EfPoolRecordTaskService service =
            new EfPoolRecordTaskService(tasks, bindings, characters, weapons, null);

    private EfPlayerPoolRecordTask runTask(String roles) {
        EfPlayerPoolRecordTask task = new EfPlayerPoolRecordTask();
        task.setTaskId("task");
        task.setOwnerUid(9L);
        task.setToken("secret");
        task.setCreateTime(new Date());
        when(tasks.selectFirstByStartFlagFalseOrderByCreateTimeAsc()).thenReturn(task);
        when(tasks.selectById("task")).thenReturn(task);
        try (var http = mockStatic(HttpClientUtil.class)) {
            http.when(() -> HttpClientUtil.postJson(endsWith("/grant"), anyMap(), anyString()))
                    .thenReturn("{\"data\":{\"token\":\"test\"}}");
            http.when(() -> HttpClientUtil.postJson(endsWith("/u8_token_by_uid"), anyMap(),
                            contains("\"uid\":\"hg\"")))
                    .thenReturn("{\"data\":{\"token\":\"test\"}}");
            http.when(() -> HttpClientUtil.get(anyString(), anyMap())).thenReturn("""
                    {"data":{"list":[{"appCode":"endfield","bindingList":[{"uid":"hg","roles":%s}]}]}}
                    """.formatted(roles));
            service.loadingPoolRecord();
        }
        assertThat(task.getToken()).isNotEqualTo("secret");
        return task;
    }

    @Test
    void importsSelectedRoleWithServerAndNicknameAndChecksExactOwner() {
        var task = runTask("""
                [{"roleId":"other","serverId":2},{"roleId":"Role","isDefault":true,"serverId":1,
                  "serverType":"official","serverName":"官服","nickName":" ","nickname":"玩家"}]
                """);
        assertThat(task.getCompleteFlag()).isTrue();
        verify(bindings).upsertPoolRecordBinding("Role", "1", 9L, "official", "官服", "玩家");
        var binding = new EfAccountBinding();
        binding.setRoleId("Role");
        binding.setNickName("玩家");
        when(bindings.selectPoolBinding("Role", "1", 9L)).thenReturn(binding);
        var result = new ObjectMapper().valueToTree(service.checkTask("task", 9L));
        assertThat(result.size()).isEqualTo(2);
        assertThat(result.path("roleId").asText()).isEqualTo("Role");
        assertThat(result.path("nickName").asText()).isEqualTo("玩家");
        assertThat(result.has("uid")).isFalse();
        assertThatThrownBy(() -> service.checkTask("task", 10L)).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 80008);
    }

    @Test
    void missingServerUsesRequestServerAndBlankMetadataIsOmitted() {
        runTask("""
                [{"roleId":"Role","nickName":"昵称","serverType":" ","serverName":"%s"}]
                """.formatted("x".repeat(65)));
        verify(bindings).upsertPoolRecordBinding("Role", "1", 9L, null, null, "昵称");
    }

    @Test
    void unsupportedServerStopsBeforeAnyRecordOrBindingWriteAndEndsPolling() {
        var task = runTask("""
                [{"roleId":"Role","serverId":"2"}]
                """);
        assertThat(task.getCompleteFlag()).isFalse();
        verifyNoInteractions(characters, weapons, bindings);
        assertThatThrownBy(() -> service.checkTask("task", 9L)).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 10001).hasMessageContaining("服务器 1");
    }

    @Test
    void missingRoleIdFailsWithoutAuthorizingARead() {
        runTask("""
                [{"serverId":"1"}]
                """);
        verifyNoInteractions(characters, weapons, bindings);
        assertThatThrownBy(() -> service.checkTask("task", 9L)).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 40005);
    }

    @Test
    void failedCharacterBatchStopsBeforeWeaponsAndBinding() {
        doThrow(new IllegalStateException("干员写入失败")).when(characters).saveCharacterPoolRecordAsync(any());
        assertFailedImport();
        verifyNoInteractions(weapons);
    }

    @Test
    void failedWeaponBatchDoesNotCompleteTaskOrBindRole() {
        doThrow(new IllegalStateException("武器写入失败")).when(weapons).saveWeaponPoolRecordAsync(any());
        assertFailedImport();
        verify(characters).saveCharacterPoolRecordAsync(any());
    }

    private void assertFailedImport() {
        var task = runTask("""
                [{"roleId":"Role","serverId":"1"}]
                """);
        assertThat(task.getCompleteFlag()).isFalse();
        verifyNoInteractions(bindings);
        assertThatThrownBy(() -> service.checkTask("task", 9L)).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 40005).hasMessageContaining("请重新导入");
    }

    @Test
    void playerBindingAloneDoesNotAuthorizePoolReads() {
        assertThatThrownBy(() -> service.getPoolRecordData(9L, "Role")).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 80008);
        verifyNoInteractions(characters, weapons);
    }
}
