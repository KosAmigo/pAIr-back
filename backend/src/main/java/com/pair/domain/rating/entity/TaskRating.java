package com.pair.domain.rating.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 과제 하나의 첫 응시 누적값 (task_ratings). 평균 점수 = scoreSum / scoredCount, 사람 수 = scoredCount.
 * rating 은 Elo 상대값(과제 MMR)으로 화면에는 보여 주지 않는다.
 */
@Entity
@Table(name = "task_ratings")
public class TaskRating {

    @Id
    @Column(name = "task_id")
    private Long taskId;

    @Column(name = "scored_count", nullable = false)
    private int scoredCount;

    /** 0~100 점수의 합 */
    @Column(name = "score_sum", nullable = false)
    private double scoreSum;

    /** 반영할 때(갱신 전) 응시자 MMR 의 합 */
    @Column(name = "taker_mmr_sum", nullable = false)
    private double takerMmrSum;

    @Column(nullable = false)
    private double rating;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected TaskRating() {}

    public TaskRating(Long taskId, double rating, Instant at) {
        this.taskId = taskId;
        this.rating = rating;
        this.updatedAt = at;
    }

    public Long getTaskId() { return taskId; }
    public int getScoredCount() { return scoredCount; }
    public double getScoreSum() { return scoreSum; }
    public double getTakerMmrSum() { return takerMmrSum; }
    public double getRating() { return rating; }

    /** 평균 점수(0~100). 아직 없으면 null */
    public Double averageScore() {
        return scoredCount == 0 ? null : scoreSum / scoredCount;
    }

    /** 첫 응시 하나를 더하고 과제 MMR 을 새로 정한다 */
    public void add(double score, double takerMmrBefore, double newRating, Instant at) {
        scoredCount++;
        scoreSum += score;
        takerMmrSum += takerMmrBefore;
        rating = newRating;
        updatedAt = at;
    }
}
