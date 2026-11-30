package com.pair.domain.rating.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** 사용자 하나의 현재 MMR (user_ratings). seasonId 는 마지막으로 반영한 시즌 */
@Entity
@Table(name = "user_ratings")
public class UserRating {

    @Id
    @Column(name = "user_id")
    private Long userId;

    @Column(nullable = false)
    private double mmr;

    /** 지금까지 반영한 응시 수(배치·K 단계) */
    @Column(name = "rated_count", nullable = false)
    private int ratedCount;

    @Column(name = "season_id", nullable = false)
    private int seasonId;

    /** 이번 시즌에 반영한 응시 수(시즌 초반 K) */
    @Column(name = "season_rated_count", nullable = false)
    private int seasonRatedCount;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected UserRating() {}

    public UserRating(Long userId, double mmr, int seasonId, Instant at) {
        this.userId = userId;
        this.mmr = mmr;
        this.seasonId = seasonId;
        this.updatedAt = at;
    }

    public Long getUserId() { return userId; }
    public double getMmr() { return mmr; }
    public int getRatedCount() { return ratedCount; }
    public int getSeasonId() { return seasonId; }
    public int getSeasonRatedCount() { return seasonRatedCount; }

    /** 새 시즌으로 넘어간다(반쯤 초기화한 MMR 을 받는다) */
    public void enterSeason(int seasonId, double resetMmr) {
        this.seasonId = seasonId;
        this.mmr = resetMmr;
        this.seasonRatedCount = 0;
    }

    public void apply(double newMmr, Instant at) {
        mmr = newMmr;
        ratedCount++;
        seasonRatedCount++;
        updatedAt = at;
    }
}
