package com.orange.entity.dto.akoperator;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record AkAccountNoteUpdateRequest(
        @NotBlank(message = "akUid 不能为空") String akUid,
        @NotBlank(message = "source 不能为空") String source,
        @NotNull(message = "note 必须提供")
        @Size(max = 255, message = "note 最多 255 个字符") String note) {}
