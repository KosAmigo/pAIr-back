package com.pair.domain.attempt.dto;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** cases: 실행할 사례 이름(sample_1, my_1 …). 없거나 null 이면 전부 실행 */
public record RunRequest(@Size(max = 100) List<@NotBlank @Size(max = 100) String> cases) {}
