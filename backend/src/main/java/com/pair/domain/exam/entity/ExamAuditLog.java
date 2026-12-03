package com.pair.domain.exam.entity;

import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 콘솔에서 회차·대상자를 바꾼 기록 1건 (누가, 언제, 무엇을, 어느 대상에). 추가만 하고 고치거나 지우지 않는다.
 * 대상 번호는 외래 키 없이 둔다: 대상자를 빼거나 개인정보를 파기해도 기록은 남는다. 이름·이메일은 넣지 않는다.
 */
@Entity
@Table(name = "exam_audit_logs")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ExamAuditLog {

    /** 기록하는 행동 */
    public enum Action {
        SESSION_CREATED, SESSION_UPDATED, SESSION_CANCELED,
        PARTICIPANTS_ADDED, PARTICIPANT_REMOVED, INVITE_RESENT,
        LINK_RESTORED, LINKS_RESTORED_ALL,
        RETENTION_EXTENDED, RESCUE_REQUESTED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "audit_id")
    private Long id;

    @Column(name = "company_id", nullable = false, updatable = false)
    private Long companyId;

    @Column(name = "session_id", updatable = false)
    private Long sessionId;

    @Column(name = "participant_id", updatable = false)
    private Long participantId;

    @Column(name = "actor_id", nullable = false, updatable = false)
    private Long actorId;

    @Column(name = "actor_role", nullable = false, length = 16, updatable = false)
    private String actorRole;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40, updatable = false)
    private Action action;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private String summary;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public ExamAuditLog(Long companyId, Long sessionId, Long participantId, Long actorId, String actorRole, Action action,
            String summary, Instant createdAt) {
        this.companyId = companyId;
        this.sessionId = sessionId;
        this.participantId = participantId;
        this.actorId = actorId;
        this.actorRole = actorRole;
        this.action = action;
        this.summary = summary;
        this.createdAt = createdAt;
    }
}
