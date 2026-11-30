package com.pair.domain.rating.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 끝난 시즌의 사용자별 결과 (season_results). 그 시즌에 반영된 응시가 있는 사람만.
 * mmr 은 그 시즌 마지막 반영 뒤 MMR, tier 는 시즌 끝 경계값 기준(비공개·배치 중도 참고 티어),
 * rankNo 는 공개 동의 + 배치 완료인 사람 사이의 순위(아니면 null). 원장(rating_events)에서 다시 만들 수 있다.
 */
@Entity
@Table(name = "season_results")
public class SeasonResult {

    @EmbeddedId
    private SeasonResultKey id;

    @Column(nullable = false)
    private double mmr;

    @Column(length = 20)
    private String tier;

    @Column(name = "rank_no")
    private Integer rankNo;

    /** 시즌 끝까지의 누적 반영 횟수 */
    @Column(name = "rated_count", nullable = false)
    private int ratedCount;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected SeasonResult() {}

    public SeasonResult(int seasonId, Long userId, double mmr, String tier, Integer rankNo, int ratedCount, Instant createdAt) {
        this.id = new SeasonResultKey(seasonId, userId);
        this.mmr = mmr;
        this.tier = tier;
        this.rankNo = rankNo;
        this.ratedCount = ratedCount;
        this.createdAt = createdAt;
    }

    public int getSeasonId() { return id.getSeasonId(); }
    public Long getUserId() { return id.getUserId(); }
    public double getMmr() { return mmr; }
    public String getTier() { return tier; }
    public Integer getRankNo() { return rankNo; }
    public int getRatedCount() { return ratedCount; }
}
