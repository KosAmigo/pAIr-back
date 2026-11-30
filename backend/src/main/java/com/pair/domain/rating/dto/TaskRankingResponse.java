package com.pair.domain.rating.dto;

import java.time.Instant;
import java.util.List;

/**
 * 과제별 최고점 랭킹 (GET /api/tasks/{taskId}/ranking). 이번 시즌에 채점된 그 과제 응시(재응시·복기 포함) 중
 * 사람마다 최고 점수로 줄 세운다. 목록은 랭킹 공개 동의자만, 내 기록은 공개 여부와 관계없이 나에게 보인다.
 *
 * @param participants 목록에 오른 사람 수(공개 동의자)
 * @param me           내 기록(이번 시즌에 이 과제 점수가 없거나 일반 회원이 아니면 null)
 */
public record TaskRankingResponse(String taskId, String title, RankingResponse.Season season, int participants, Me me,
                                  List<Entry> entries, int page, int size, long totalElements, int totalPages) {

    /**
     * best: 최고 점수(0~100), attempts: 이번 시즌 채점된 응시 수, reviews: 그중 복기 분기 수, achievedAt: 최고 점수를 낸 때(같으면 최근).
     * rank·topPercent 는 공개 동의자 사이의 위치. 비공개면 rank 는 null 이고 topPercent 는 참고값.
     */
    public record Me(double best, int attempts, int reviews, Instant achievedAt, boolean rankingPublic, Integer rank, Double topPercent) {}

    public record Entry(int rank, String nickname, double best, int reviews, Instant achievedAt, boolean me) {}
}
