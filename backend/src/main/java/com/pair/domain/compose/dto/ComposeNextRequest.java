package com.pair.domain.compose.dto;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** index: 0부터 세는 칸 번호. excludeTaskIds: 빼고 싶은 과제 code(다른 칸에 고른 것과 지금 칸의 것) */
public record ComposeNextRequest(@NotBlank String job, @NotNull Integer totalMinutes, @NotBlank String focus, @NotNull Integer index,
        List<String> excludeTaskIds, Long seed) {}
