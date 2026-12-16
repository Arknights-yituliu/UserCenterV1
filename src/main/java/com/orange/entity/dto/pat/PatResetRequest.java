package com.orange.entity.dto.pat;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** 仅允许指定原令牌，签发参数全部从原记录继承。 */
public record PatResetRequest(@NotNull(message = "id 不能为空") @Positive(message = "id 必须为正数") Long id) {
}
