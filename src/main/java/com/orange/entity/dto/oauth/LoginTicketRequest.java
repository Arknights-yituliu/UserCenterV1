package com.orange.entity.dto.oauth;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.NotBlank;

/** 登录页原样转交本次 authorize 的参数，票据仅可用于同一组参数。 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LoginTicketRequest(
        @NotBlank String responseType,
        @NotBlank String clientId,
        @NotBlank String redirectUri,
        String scope,
        String state,
        String codeChallenge,
        String codeChallengeMethod) {}
