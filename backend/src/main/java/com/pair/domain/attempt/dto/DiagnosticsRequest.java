package com.pair.domain.attempt.dto;

import java.util.Map;

import jakarta.validation.constraints.Size;

/** files: 화면의 저장 전 파일(경로 → 내용). 개수, 경로, 내용 한도는 작업 파일 크기보다 넉넉하게 잡은 안전망이다 */
public record DiagnosticsRequest(@Size(max = 100) Map<@Size(max = 300) String, @Size(max = 1_000_000) String> files) {}
