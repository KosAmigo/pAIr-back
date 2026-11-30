package com.pair.domain.rating.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * MMR 에 반영한 응시 하나 (rating_events, 추가만 한다). 그때의 입력(점수·기대 점수·K·과제 MMR)을 남겨
 * 변동 이유를 보여 주고, 규칙을 바꾸면 처음부터 다시 계산한다. attemptId 유일.
 */
@Entity
@Table(name = "rating_events")
public class RatingEvent {

    /** 지금은 첫 응시만. 나중에 복기 보너스 등을 더한다(기획안 §10) */
    public enum Type { FIRST_ATTEMPT }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "event_id")
    private Long id;

    @Column(name = "attempt_id", nullable = false, unique = true)
    private Long attemptId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Type type;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "task_id", nullable = false)
    private Long taskId;

    @Column(name = "season_id", nullable = false)
    private int seasonId;

    /** 0~100 */
    @Column(nullable = false)
    private double score;

    /** 기대 점수 E (0~1) */
    @Column(nullable = false)
    private double expected;

    @Column(nullable = false)
    private double k;

    @Column(name = "user_mmr_before", nullable = false)
    private double userMmrBefore;

    @Column(name = "user_mmr_after", nullable = false)
    private double userMmrAfter;

    @Column(name = "task_rating_before", nullable = false)
    private double taskRatingBefore;

    @Column(name = "scored_at", nullable = false)
    private Instant scoredAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected RatingEvent() {}

    public RatingEvent(Long attemptId, Type type, Long userId, Long taskId, int seasonId, double score, double expected, double k,
                       double userMmrBefore, double userMmrAfter, double taskRatingBefore, Instant scoredAt, Instant createdAt) {
        this.attemptId = attemptId;
        this.type = type;
        this.userId = userId;
        this.taskId = taskId;
        this.seasonId = seasonId;
        this.score = score;
        this.expected = expected;
        this.k = k;
        this.userMmrBefore = userMmrBefore;
        this.userMmrAfter = userMmrAfter;
        this.taskRatingBefore = taskRatingBefore;
        this.scoredAt = scoredAt;
        this.createdAt = createdAt;
    }

    public Long getAttemptId() { return attemptId; }
    public Type getType() { return type; }
    public Long getUserId() { return userId; }
    public Long getTaskId() { return taskId; }
    public int getSeasonId() { return seasonId; }
    public double getScore() { return score; }
    public double getExpected() { return expected; }
    public double getK() { return k; }
    public double getUserMmrBefore() { return userMmrBefore; }
    public double getUserMmrAfter() { return userMmrAfter; }
    public double getTaskRatingBefore() { return taskRatingBefore; }
    public Instant getScoredAt() { return scoredAt; }
}
