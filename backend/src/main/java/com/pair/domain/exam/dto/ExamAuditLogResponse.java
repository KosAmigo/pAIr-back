package com.pair.domain.exam.dto;

import java.time.Instant;

import com.pair.domain.exam.entity.ExamAuditLog;

/** 감사 기록 1건. summary 는 JSON 문자열 그대로 (개인정보 없음) */
public record ExamAuditLogResponse(Long id, Long companyId, Long sessionId, Long participantId, Long actorId, String actorRole,
        ExamAuditLog.Action action, String summary, Instant createdAt) {

    public static ExamAuditLogResponse from(ExamAuditLog l) {
        return new ExamAuditLogResponse(l.getId(), l.getCompanyId(), l.getSessionId(), l.getParticipantId(), l.getActorId(),
                l.getActorRole(), l.getAction(), l.getSummary(), l.getCreatedAt());
    }
}
