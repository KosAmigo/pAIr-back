package com.pair.domain.scoring.entity;

import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 실전 시험 채점의 배치 작업 (응시 하나 = 행 하나). status: WAITING(진행 중) / DONE / FAILED.
 * batches: 보낸 배치 ID (이름 → ID), known: 받은 결과 (custom_id → 답). 둘 다 JSON 문자열.
 */
@Entity
@Table(name = "scoring_batches")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ScoringBatch {

    public static final String WAITING = "WAITING";
    public static final String DONE = "DONE";
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "batch_job_id")
    private Long id;

    @Column(name = "attempt_id", nullable = false)
    private Long attemptId;

    @Column(name = "scoring_id", nullable = false)
    private Long scoringId;

    @Column(nullable = false)
    private int round;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private String batches = "{}";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private String known = "{}";

    @Column(name = "accepted_at", nullable = false)
    private Instant acceptedAt;

    @Column(name = "deadline_at", nullable = false)
    private Instant deadlineAt;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(nullable = false)
    private boolean fallback;

    @Column(nullable = false)
    private int failures;

    @Column(columnDefinition = "text")
    private String error;

    @Column(name = "finished_at")
    private Instant finishedAt;

    public ScoringBatch(Long attemptId, Long scoringId, Instant acceptedAt, Instant deadlineAt) {
        this.attemptId = attemptId;
        this.scoringId = scoringId;
        this.acceptedAt = acceptedAt;
        this.deadlineAt = deadlineAt;
        this.status = WAITING;
    }

    /** 새 단계 배치를 보낸 뒤 */
    public void sent(int round, String batches) {
        this.round = round;
        this.batches = batches;
        this.failures = 0;
    }

    /** 결과를 받아 known 을 갱신하고 보낸 배치 목록을 비운다 */
    public void collected(String known) {
        this.known = known;
        this.batches = "{}";
        this.failures = 0;
    }

    /** 대기 시간을 넘겨 남은 호출을 바로 호출로 처리하기로 함 */
    public void fallbackToLive(String known) {
        this.known = known;
        this.batches = "{}";
        this.fallback = true;
    }

    /** 확인·생성 실패 한 번. 연속 실패 횟수를 돌려준다 */
    public int failedOnce(String error) {
        this.error = error;
        return ++failures;
    }

    public void noteError(String error) {
        this.error = error;
    }

    public void done(Instant at) {
        this.status = DONE;
        this.finishedAt = at;
    }

    public void fail(String error, Instant at) {
        this.status = FAILED;
        this.error = error;
        this.finishedAt = at;
    }
}
