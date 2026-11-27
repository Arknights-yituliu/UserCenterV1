package com.orange.entity.dto.akoperator;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record AkProfileCreateRequest(
        @NotBlank(message = "profileUid 不能为空") String profileUid,
        @Pattern(regexp = "[a-zA-Z0-9_-]{1,32}", message = "origin 须为 1 至 32 位平台标识") String origin) {}
