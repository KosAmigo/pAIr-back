package com.pair.domain.attempt.dto;

import java.util.Map;

import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** offset 은 path 파일 안의 글자 위치(0부터). */
public record CursorRequest(
        @Size(max = 100) Map<@Size(max = 300) String, @Size(max = 1_000_000) String> files,
        @Size(max = 300) String path,
        @PositiveOrZero int offset) {}
