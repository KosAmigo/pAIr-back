package com.pair.domain.exam.dto;

/** 추론 서버 → 백엔드 주소 등록 본문 (POST /internal/vision/register) */
public record VisionRegisterRequest(String url) {
}
