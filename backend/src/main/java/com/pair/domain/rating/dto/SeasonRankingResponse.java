package com.pair.domain.rating.dto;

import java.util.List;

/**
 * 끝난 시즌의 최종 순위 (GET /api/rankings/seasons/{season}). 시즌이 끝날 때 저장한 결과(season_results)를 보여 준다.
 * 목록은 그때 랭킹 공개 + 배치 완료였던 사람(순위가 있는 사람)만, 내 결과는 순위가 없어도 나에게 보인다.
 */
public record SeasonRankingResponse(RankingResponse.Season season, int participants, Me me, List<Entry> entries,
                                    int page, int size, long totalElements, int totalPages) {

    /** 시즌 끝 MMR·티어(배치 중이면 null)·순위(목록에 없으면 null)·받은 보상 크레딧(없으면 null) */
    public record Me(int mmr, String tier, Integer rank, int ratedCount, Integer rewardCredits) {}

    public record Entry(int rank, String nickname, String tier, int mmr, int ratedCount, boolean me) {}
}
