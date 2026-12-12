package com.pair.domain.exam.service;

import java.time.Clock;
import java.util.Map;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.dto.ExamAuditLogResponse;
import com.pair.domain.exam.entity.ExamAuditLog;
import com.pair.domain.exam.repository.ExamAuditLogRepository;
import com.pair.global.error.BadRequestException;
import com.pair.global.security.CurrentUser;

import lombok.RequiredArgsConstructor;

/**
 * 콘솔 변경 감사 기록. 기록은 부르는 쪽의 트랜잭션에 참여하므로, 변경이 롤백되면 기록도 함께 사라진다 (MANDATORY).
 * summary 에는 건수·바뀐 항목 같은 요약만 넣고 이름·이메일은 넣지 않는다.
 */
@Service
@RequiredArgsConstructor
public class ExamAuditService {

    private static final int MAX_PAGE_SIZE = 100;

    private final ExamAuditLogRepository logs;
    private final ObjectMapper json;
    private final Clock clock;

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(CurrentUser actor, Long companyId, Long sessionId, Long participantId, ExamAuditLog.Action action,
            Map<String, Object> summary) {
        logs.save(new ExamAuditLog(companyId, sessionId, participantId, actor.userId(), actor.role().name(), action,
                toJson(summary), clock.instant()));
    }

    /** 바깥 트랜잭션이 없는 호출(대상자별 짧은 트랜잭션으로 일하는 복구 등)이 기록만 따로 커밋할 때 쓴다 */
    @Transactional
    public void recordAlone(CurrentUser actor, Long companyId, Long sessionId, Long participantId, ExamAuditLog.Action action,
            Map<String, Object> summary) {
        record(actor, companyId, sessionId, participantId, action, summary);
    }

    @Transactional(readOnly = true)
    public Page<ExamAuditLogResponse> ofSession(Long sessionId, int page, int size) {
        return logs.findBySessionIdOrderByIdDesc(sessionId, pageOf(page, size)).map(ExamAuditLogResponse::from);
    }

    @Transactional(readOnly = true)
    public Page<ExamAuditLogResponse> ofCompany(Long companyId, int page, int size) {
        return logs.findByCompanyIdOrderByIdDesc(companyId, pageOf(page, size)).map(ExamAuditLogResponse::from);
    }

    private static PageRequest pageOf(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) throw new BadRequestException("페이지 또는 크기가 올바르지 않습니다.");
        return PageRequest.of(page, size);
    }

    private String toJson(Map<String, Object> summary) {
        try {
            return json.writeValueAsString(summary);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("감사 기록 요약을 만들지 못했습니다.", e);
        }
    }
}
