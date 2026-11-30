package com.pair.domain.rating.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;

/** 시즌 결과의 키: (시즌, 사용자) */
@Embeddable
public class SeasonResultKey implements Serializable {

    @Column(name = "season_id", nullable = false)
    private int seasonId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    protected SeasonResultKey() {}

    public SeasonResultKey(int seasonId, Long userId) {
        this.seasonId = seasonId;
        this.userId = userId;
    }

    public int getSeasonId() { return seasonId; }
    public Long getUserId() { return userId; }

    @Override
    public boolean equals(Object o) {
        return o instanceof SeasonResultKey k && k.seasonId == seasonId && Objects.equals(k.userId, userId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(seasonId, userId);
    }
}
