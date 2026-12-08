package com.pair.domain.attempt.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;

/** turn: 질문 턴 번호, index: 그 턴의 수정 제안 순번(0부터), action: apply | reject */
public record EditDecisionRequest(
        @PositiveOrZero int turn,
        @PositiveOrZero int index,
        @NotBlank @Pattern(regexp = "apply|reject") String action) {}
