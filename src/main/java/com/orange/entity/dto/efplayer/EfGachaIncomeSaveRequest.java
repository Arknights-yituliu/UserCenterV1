package com.orange.entity.dto.efplayer;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.List;

public record EfGachaIncomeSaveRequest(@NotBlank @Size(max = 32) String roleId,
                           @NotNull @Size(max = 16) String serverId,
                           @NotEmpty @Size(max = 15000) List<@NotNull @Valid EfGachaIncomeEntry> records) {}
