package com.pair.domain.attempt.entity;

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

/** 다시 채점으로 바뀌기 전의 이전 리포트 사본. 추가만 한다 */
@Entity
@Table(name = "attempt_report_history")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AttemptReportHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "history_id")
    private Long id;

    @Column(name = "attempt_id", nullable = false)
    private Long attemptId;

    @Column(length = 16)
    private String scheme;

    private Integer total;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private String report;

    @Column(nullable = false, length = 40)
    private String reason;

    @Column(name = "report_updated_at")
    private Instant reportUpdatedAt;

    @Column(name = "archived_at", nullable = false)
    private Instant archivedAt;

    public AttemptReportHistory(Long attemptId, String scheme, Integer total, String report, String reason,
            Instant reportUpdatedAt, Instant archivedAt) {
        this.attemptId = attemptId;
        this.scheme = scheme;
        this.total = total;
        this.report = report;
        this.reason = reason;
        this.reportUpdatedAt = reportUpdatedAt;
        this.archivedAt = archivedAt;
    }
}
