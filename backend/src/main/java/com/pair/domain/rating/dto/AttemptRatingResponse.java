package com.pair.domain.rating.dto;

/**
 * 응시 하나의 MMR 변화 (GET /api/attempts/{id}/rating, 리포트 화면의 MMR 카드).
 * status: APPLIED(반영됨) / PENDING(첫 응시인데 아직 채점·반영 전) / RETAKE(같은 과제 재응시라 반영 안 함)
 *         / REVIEW(복기 분기라 반영 안 함) / NOT_RATED(실전 시험·기업·관리자 계정 등 MMR 대상 아님).
 * APPLIED 일 때만 나머지 값이 있다. expected 는 기대 점수(0~100), placementCount 는 이 응시까지의 반영 횟수.
 */
public record AttemptRatingResponse(String status, Double score, Double expected, Integer before, Integer after, Integer delta,
                                    Double k, Integer placementCount, int placementNeeded, Integer seasonId) {

    public static AttemptRatingResponse of(String status, int placementNeeded) {
        return new AttemptRatingResponse(status, null, null, null, null, null, null, null, placementNeeded, null);
    }
}
