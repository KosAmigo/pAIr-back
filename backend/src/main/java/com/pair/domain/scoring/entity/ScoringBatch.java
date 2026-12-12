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

/** status: WAITING(진행 중) / DONE / FAILED. batches: 보낸 배치 ID(이름 → ID), known: 받은 결과(custom_id → 답). 둘 다 JSON 문자열. */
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

    /** 임대(claim)할 때마다 올라간다. 임대를 잃은 서버가 늦게 저장하면 번호가 달라 거부된다 */
    @jakarta.persistence.Version
    @Column(nullable = false)
    private long version;

    /** 이 시각까지 한 서버가 처리 중(임대). 비었거나 지났으면 다른 서버가 잡을 수 있다 */
    @Column(name = "lease_until")
    private Instant leaseUntil;

    /** 아직 배치로 보내지 않은 요청(JSON). 모아 한 배치로 보낸 뒤 비운다 */
    @Column(columnDefinition = "text")
    private String outbox;

    @Column(name = "outbox_at")
    private Instant outboxAt;

    public ScoringBatch(Long attemptId, Long scoringId, Instant acceptedAt, Instant deadlineAt) {
        this.attemptId = attemptId;
        this.scoringId = scoringId;
        this.acceptedAt = acceptedAt;
        this.deadlineAt = deadlineAt;
        this.status = WAITING;
    }

    public void sent(int round, String batches) {
        this.round = round;
        this.batches = batches;
        this.failures = 0;
    }

    /** 보낼 요청을 대기열에 넣는다(배치는 모아서 한 번에 만든다). 연속 실패는 지운다 */
    public void queued(int round, String outbox, Instant at) {
        this.round = round;
        this.outbox = outbox;
        this.outboxAt = at;
        this.failures = 0;
    }

    /** 대기열의 요청을 배치로 보냈다 */
    public void flushed(String batches) {
        this.batches = batches;
        this.outbox = null;
        this.outboxAt = null;
        this.failures = 0;
    }

    public void clearOutbox() {
        this.outbox = null;
        this.outboxAt = null;
    }

    public void releaseLease() {
        this.leaseUntil = null;
    }

    public void collected(String known) {
        this.known = known;
        this.batches = "{}";
        this.failures = 0;
    }

    public void fallbackToLive(String known) {
        this.known = known;
        this.batches = "{}";
        this.fallback = true;
    }

    /** 연속 실패 횟수를 돌려준다 */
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
