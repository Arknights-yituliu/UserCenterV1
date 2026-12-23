package com.orange.entity.dto.efplayer;

import jakarta.validation.constraints.*;

/** 终末地单笔货币变动。 */
public record EfGachaIncomeEntry(@NotBlank @Size(max = 128) @Pattern(regexp = "\\S+") String seqId,
                                 @NotNull @Pattern(regexp = "jade|stone|quota") String key,
                                 @Min(100000000000L) @Max(9999999999999L) long time,
                                 @NotNull @Min(-2147483647L) @Max(2147483647L) Long amount,
                                 @NotNull @Size(max = 128) String source) {}
