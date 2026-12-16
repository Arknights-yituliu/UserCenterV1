package com.orange.entity.dto.efplayer;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** 角色和服务器取自绑定列表。空服务器仅匹配空服务器的绑定。 */
public record EfAccountNoteUpdateRequest(
        @NotBlank(message = "roleId 不能为空") String roleId,
        @NotNull(message = "serverId 必须提供") String serverId,
        @NotNull(message = "note 必须提供") String note) {}
