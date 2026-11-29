package com.orange.entity.dto.akoperator;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record AkProfileCreateRequest(
        @NotBlank(message = "subaccountUid 不能为空") String subaccountUid,
        @JsonAlias("origin")
        @Pattern(regexp = "[a-zA-Z0-9_-]{1,32}", message = "source 须为 1 至 32 位平台标识") String source,
        @Size(max = 255, message = "note 最多 255 个字符") String note) {}
