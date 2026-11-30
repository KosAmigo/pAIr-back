package com.pair.domain.exam.dto;

/** 주소 등록 응답. changed 는 이전과 다른 주소였는지 */
public record VisionRegisterResponse(String url, boolean changed) {
}
