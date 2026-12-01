package com.pair.domain.rating.dto;

import java.time.Instant;
import java.util.List;

/**
 * MMR 랭킹 화면 (GET /api/rankings). 목록은 랭킹 공개에 동의한 사람만, 내 기록은 공개 여부와 관계없이 나에게 보인다.
 *
 * @param season     지금 시즌
 * @param population 티어 계산 대상 수(공개 동의 + 배치 완료 + 이번 시즌 반영 1회 이상)
 * @param me         내 기록(일반 회원이 아니면 null)
 * @param entries    이 페이지의 순위 목록
 */
public record RankingResponse(Season season, int population, Me me, List<Entry> entries,
                              int page, int size, long totalElements, int totalPages,
                              /** 시즌이 끝날 때 티어별 보상 크레딧(순위가 있는 사람만) */
                              java.util.Map<String, Integer> tierRewards) {

    /** id 0 은 시즌 1 이전. startsAt 은 시즌 0 이면 null */
    public record Season(int id, Instant startsAt, Instant endsAt) {}

    /**
     * 내 기록. mmr 이 null 이면 아직 반영된 응시가 없다.
     * tier·topPercent 는 내가 모집단 밖이어도(비공개·배치 중·이번 시즌 미참여) 지금 경계값에 대어 본 참고값이다.
     */
    public record Me(String nickname, boolean rankingPublic, Integer mmr, int ratedCount, int placementNeeded,
                     int seasonRatedCount, String status, String tier, Double topPercent, Integer rank) {}

    /**
     * 한 줄. status: RANKED(티어 있음) / PLACEMENT(배치 중) / INACTIVE(이번 시즌 반영 없음).
     * tier 는 RANKED 일 때만.
     */
    public record Entry(int rank, String nickname, String tier, String status, int mmr, int ratedCount, boolean me) {}
}
