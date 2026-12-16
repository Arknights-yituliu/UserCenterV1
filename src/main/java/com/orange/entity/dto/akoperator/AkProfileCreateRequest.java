package com.orange.entity.dto.akoperator;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record AkProfileCreateRequest(
        // 省略时由服务端分配空位，显式传入时沿用原 UID 校验。
        String subaccountUid,
        @Pattern(regexp = "[a-zA-Z0-9_-]{1,32}", message = "source 须为 1 至 32 位平台标识") String source,
        @Size(max = 255, message = "note 最多 255 个字符") String note) {}
