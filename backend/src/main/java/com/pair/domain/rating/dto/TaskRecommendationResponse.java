package com.pair.domain.rating.dto;

/**
 * 추천 과제 하나 (GET /api/recommendations/tasks).
 * reason: RESUME(풀던 응시 이어서) / NEW(처음 풀 과제, 내 MMR 로 조금 어려운 것) / RETRY(다 풀었을 때 최고점을 올릴 과제).
 *
 * @param taskId        과제 코드
 * @param track         dev | biz
 * @param expectedScore 내 MMR 로 예상하는 점수(0~100, 소수 한 자리)
 * @param averageScore  그 과제 첫 응시 평균 점수(없으면 null)
 * @param people        응시하고 채점까지 받은 사람 수
 * @param attemptId     RESUME 일 때 이어 풀 응시
 * @param bestScore     RETRY 일 때 내 최고 점수
 */
public record TaskRecommendationResponse(String taskId, String title, String track, int minutes, String reason,
                                         double expectedScore, Double averageScore, int people, String attemptId, Double bestScore) {}
