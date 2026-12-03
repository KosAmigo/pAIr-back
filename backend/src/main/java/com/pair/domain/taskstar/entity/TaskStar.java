package com.pair.domain.taskstar.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 과제 별점 (task_stars). 사용자·과제(언어판이면 기준 과제)마다 하나이고 다시 주면 고친다.
 * score 는 별점을 준 응시의 점수(0~100)로, 팝업에서 점수 구간별 평균을 낼 때 쓴다. 다시 줄 때 새 응시 기준으로 바뀐다.
 */
@Entity
@Table(name = "task_stars")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TaskStar {

    @EmbeddedId
    private TaskStarKey id;

    @JdbcTypeCode(SqlTypes.SMALLINT)
    @Column(nullable = false)
    private int stars;

    @Column(name = "attempt_id", nullable = false)
    private Long attemptId;

    @JdbcTypeCode(SqlTypes.SMALLINT)
    @Column(nullable = false)
    private int score;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public TaskStar(Long userId, Long taskId, int stars, Long attemptId, int score, Instant at) {
        this.id = new TaskStarKey(userId, taskId);
        this.stars = stars;
        this.attemptId = attemptId;
        this.score = score;
        this.createdAt = at;
        this.updatedAt = at;
    }

    public void change(int stars, Long attemptId, int score, Instant at) {
        this.stars = stars;
        this.attemptId = attemptId;
        this.score = score;
        this.updatedAt = at;
    }
}
