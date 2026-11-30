package com.pair.domain.rating.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 티어 경계값 (tier_cutoffs). 계산할 때마다 한 줄 추가한다(지난 값도 남김).
 * cutoffs 는 티어별 최저 MMR JSON(예: {"DIAMOND":1612.3,"PLATINUM":1540.0,...}), 그 티어에 사람이 없으면 빠진다.
 */
@Entity
@Table(name = "tier_cutoffs")
public class TierCutoff {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "cutoff_id")
    private Long id;

    @Column(name = "season_id", nullable = false)
    private int seasonId;

    /** 티어 계산 대상 사람 수 */
    @Column(nullable = false)
    private int population;

    @Column(nullable = false, columnDefinition = "text")
    private String cutoffs;

    @Column(name = "computed_at", nullable = false)
    private Instant computedAt;

    protected TierCutoff() {}

    public TierCutoff(int seasonId, int population, String cutoffs, Instant computedAt) {
        this.seasonId = seasonId;
        this.population = population;
        this.cutoffs = cutoffs;
        this.computedAt = computedAt;
    }

    public int getSeasonId() { return seasonId; }
    public int getPopulation() { return population; }
    public String getCutoffs() { return cutoffs; }
    public Instant getComputedAt() { return computedAt; }
}
