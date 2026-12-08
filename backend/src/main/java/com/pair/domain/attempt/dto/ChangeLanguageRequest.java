package com.pair.domain.attempt.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** language: java | python | cpp (서비스가 소문자로 바꿔 비교하므로 대소문자는 가리지 않는다) */
public record ChangeLanguageRequest(@NotBlank @Pattern(regexp = "(?i)java|python|cpp") String language) {}
