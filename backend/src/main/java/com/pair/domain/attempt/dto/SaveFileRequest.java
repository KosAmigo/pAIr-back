package com.pair.domain.attempt.dto;

import jakarta.validation.constraints.Size;

/** content 가 null 이면 빈 파일로 저장한다. 한도는 요청 전체 한도(2MB)보다 큰 값이라 그쪽이 먼저 걸리는 안전망이다 */
public record SaveFileRequest(@Size(max = 1_000_000) String content) {}
