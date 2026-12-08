package com.pair.domain.attempt.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** taskId 는 과제 code. DB tasks.code 가 VARCHAR(50) 이라 그 이상은 있을 수 없다 */
public record StartAttemptRequest(@NotBlank @Size(max = 50) String taskId) {}
