package com.pair.domain.compose.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** job: DEV|BIZ|MIX, totalMinutes: 40|60|80|120, focus: BALANCE|VERIFY|DECOMPOSE|JUDGE|DELIVER. 같은 seed 면 같은 순서 */
public record ComposeSuggestRequest(@NotBlank String job, @NotNull Integer totalMinutes, @NotBlank String focus, Long seed) {}
