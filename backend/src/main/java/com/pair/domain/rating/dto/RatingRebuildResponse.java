package com.pair.domain.rating.dto;

/** MMR 다시 계산 결과: 반영한 첫 응시 수, 사용자 수, 과제 수 */
public record RatingRebuildResponse(int applied, int users, int tasks) {}
