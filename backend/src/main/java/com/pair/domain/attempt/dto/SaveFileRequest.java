package com.pair.domain.attempt.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** content 가 빠진 요청은 파일을 비우지 않고 거절한다(빈 문자열 저장은 된다). 한도는 요청 전체 한도(2MB)보다 큰 값이라 그쪽이 먼저 걸리는 안전망이다 */
public record SaveFileRequest(@NotNull @Size(max = 1_000_000) String content) {}
