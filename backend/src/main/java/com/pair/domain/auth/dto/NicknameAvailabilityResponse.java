package com.pair.domain.auth.dto;

/** 닉네임을 쓸 수 있는지. 못 쓰면 message 에 이유 */
public record NicknameAvailabilityResponse(boolean available, String message) {}
