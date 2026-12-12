package com.pair.domain.scoring.entity;

import java.time.Instant;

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
 * 실제 응시 채점 (ERD scorings). status: RUNNING / DONE / ERROR
 * RUNNING 인 동안 채점하는 서버(workerId)가 30초마다 heartbeatAt 을 갱신한다. 2분 넘게 끊기면 다른 서버가 다시 맡는다(V45).
 */
@Entity
@Table(name = "scorings")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Scoring {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "scoring_id")
    private Long id;

    @Column(name = "attempt_id", nullable = false)
    private Long attemptId;

    @Column(name = "version_id", nullable = false)
    private Long versionId;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(columnDefinition = "text")
    private String error;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "worker_id", length = 100)
    private String workerId;

    @Column(name = "heartbeat_at")
    private Instant heartbeatAt;

    public Scoring(Long attemptId, Long versionId, Instant startedAt) {
        this(attemptId, versionId, startedAt, null);
    }

    public Scoring(Long attemptId, Long versionId, Instant startedAt, String workerId) {
        this.attemptId = attemptId;
        this.versionId = versionId;
        this.status = "RUNNING";
        this.startedAt = startedAt;
        this.workerId = workerId;
        this.heartbeatAt = startedAt;
    }

    /** 마지막 생존 신호. V45 전 기록은 신호가 없어 시작 시각으로 본다 */
    public Instant lastBeat() {
        return heartbeatAt == null ? startedAt : heartbeatAt;
    }

    /** RUNNING 일 때만 ERROR 로 바꾼다. 이미 DONE 이나 ERROR 가 된 채점은 건드리지 않는다 */
    public void fail(String error, Instant at) {
        if (!"RUNNING".equals(this.status)) return;
        this.status = "ERROR";
        this.error = error;
        this.finishedAt = at;
    }

}
