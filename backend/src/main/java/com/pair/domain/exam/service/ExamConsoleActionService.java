package com.pair.domain.exam.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.pair.domain.exam.exception.ExamSessionNotFoundException;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.exam.dto.AddParticipantsResponse;
import com.pair.domain.exam.dto.ExamSessionRequest;
import com.pair.domain.exam.dto.ParticipantInputDto;
import com.pair.domain.exam.dto.ParticipantResponse;
import com.pair.domain.exam.dto.RestoreAllResponse;
import com.pair.domain.exam.dto.RetentionResponse;
import com.pair.domain.exam.dto.SessionSummaryResponse;
import com.pair.domain.exam.entity.ExamAuditLog.Action;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.global.security.CurrentUser;

import lombok.RequiredArgsConstructor;

/**
 * 콘솔의 변경 API 를 감사 기록과 한 트랜잭션으로 묶는다. 변경이 던지면 기록도 롤백되고, 기록이 실패하면 변경도 되돌아간다.
 * 권한 확인은 컨트롤러에서 이미 끝났다. 읽기 API 와 감독관의 안내·판정은 기록하지 않는다.
 */
@Service
@RequiredArgsConstructor
public class ExamConsoleActionService {

    private final ExamSessionService sessions;
    private final ConnectionGraceService grace;
    private final SnapshotRetentionService retention;
    private final AutoSubmitService autoSubmit;
    private final ExamSessionRepository sessionRecords;
    private final ExamAuditService audit;

    @Transactional
    public SessionSummaryResponse create(CurrentUser actor, ExamSessionRequest req) {
        SessionSummaryResponse created = sessions.create(req, actor.userId());
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("title", req.title().trim());
        summary.put("startsAt", String.valueOf(req.startsAt()));
        summary.put("endsAt", String.valueOf(req.endsAt()));
        summary.put("taskCount", req.taskIds().size());
        summary.put("proctoring", req.proctoring());
        audit.record(actor, req.companyId(), created.id(), null, Action.SESSION_CREATED, summary);
        return created;
    }

    /** 바뀐 항목만 {항목: {before, after}} 로 남긴다. 아무것도 안 바뀐 수정도 한 건으로 남는다 (누가 눌렀는지) */
    @Transactional
    public SessionSummaryResponse update(CurrentUser actor, Long sessionId, ExamSessionRequest req) {
        ExamSession s = requireSession(sessionId);
        Map<String, Object> before = snapshotOf(s);
        SessionSummaryResponse updated = sessions.update(sessionId, req);
        Map<String, Object> after = snapshotOf(s);
        Map<String, Object> changes = new LinkedHashMap<>();
        after.forEach((key, value) -> {
            if (!Objects.equals(before.get(key), value)) changes.put(key, Map.of("before", nullToEmpty(before.get(key)), "after", nullToEmpty(value)));
        });
        audit.record(actor, s.getCompanyId(), sessionId, null, Action.SESSION_UPDATED, Map.of("changes", changes));
        return updated;
    }

    @Transactional
    public SessionSummaryResponse cancel(CurrentUser actor, Long sessionId) {
        SessionSummaryResponse canceled = sessions.cancel(sessionId);
        audit.record(actor, companyOf(sessionId), sessionId, null, Action.SESSION_CANCELED, Map.of());
        return canceled;
    }

    @Transactional
    public AddParticipantsResponse addParticipants(CurrentUser actor, Long sessionId, List<ParticipantInputDto> inputs) {
        return recordAdded(actor, sessionId, sessions.addParticipants(sessionId, inputs), "MANUAL");
    }

    /** dryRun(미리 보기)은 저장하지 않으므로 기록하지 않는다 */
    @Transactional
    public AddParticipantsResponse importCsv(CurrentUser actor, Long sessionId, byte[] file, boolean dryRun) {
        AddParticipantsResponse result = sessions.importCsv(sessionId, file, dryRun);
        return dryRun ? result : recordAdded(actor, sessionId, result, "FILE");
    }

    @Transactional
    public void removeParticipant(CurrentUser actor, Long sessionId, Long participantId) {
        sessions.removeParticipant(sessionId, participantId);
        audit.record(actor, companyOf(sessionId), sessionId, participantId, Action.PARTICIPANT_REMOVED, Map.of());
    }

    @Transactional
    public void resendInvite(CurrentUser actor, Long sessionId, Long participantId) {
        sessions.resendInvite(sessionId, participantId);
        audit.record(actor, companyOf(sessionId), sessionId, participantId, Action.INVITE_RESENT, Map.of());
    }

    @Transactional
    public ParticipantResponse restoreLink(CurrentUser actor, Long sessionId, Long participantId) {
        ParticipantResponse restored = grace.restore(sessionId, participantId, actor.userId());
        audit.record(actor, companyOf(sessionId), sessionId, participantId, Action.LINK_RESTORED, Map.of());
        return restored;
    }

    @Transactional
    public RestoreAllResponse restoreLinks(CurrentUser actor, Long sessionId) {
        RestoreAllResponse result = grace.restoreAllExpired(sessionId, actor.userId());
        audit.record(actor, companyOf(sessionId), sessionId, null, Action.LINKS_RESTORED_ALL, Map.of("restored", result.restored()));
        return result;
    }

    @Transactional
    public RetentionResponse extendRetention(CurrentUser actor, Long sessionId) {
        RetentionResponse view = retention.extend(sessionId, actor.userId());
        RetentionResponse.Entry last = view.history().getLast();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("seq", last.seq());
        summary.put("days", last.days());
        summary.put("expiresBefore", String.valueOf(last.expiresBefore()));
        summary.put("expiresAfter", String.valueOf(last.expiresAfter()));
        audit.record(actor, companyOf(sessionId), sessionId, null, Action.RETENTION_EXTENDED, summary);
        return view;
    }

    /**
     * 바깥 트랜잭션을 잡지 않는다: 복구는 대상자 한 명씩 짧은 트랜잭션으로 일하도록 만들어져 있어, 여기서 하나로 감싸면 모든 대상자의 행 잠금이
     * 끝까지 유지되고 한 명의 실패가 전체 롤백(500)이 된다. 감사 기록만 따로 커밋한다.
     */
    public AutoSubmitService.RescueResult rescue(CurrentUser actor, Long sessionId) {
        AutoSubmitService.RescueResult result = autoSubmit.rescue(sessionId);
        audit.recordAlone(actor, companyOf(sessionId), sessionId, null, Action.RESCUE_REQUESTED,
                Map.of("pending", result.pending(), "failed", result.failed()));
        return result;
    }

    private AddParticipantsResponse recordAdded(CurrentUser actor, Long sessionId, AddParticipantsResponse result, String source) {
        audit.record(actor, companyOf(sessionId), sessionId, null, Action.PARTICIPANTS_ADDED,
                Map.of("added", result.added(), "rejected", result.rejected().size(), "source", source));
        return result;
    }

    private ExamSession requireSession(Long sessionId) {
        return sessionRecords.findById(sessionId).orElseThrow(() -> new ExamSessionNotFoundException(sessionId));
    }

    private Long companyOf(Long sessionId) {
        return sessionRecords.findCompanyIdById(sessionId).orElseThrow(() -> new ExamSessionNotFoundException(sessionId));
    }

    private static Map<String, Object> snapshotOf(ExamSession s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", s.getTitle());
        m.put("startsAt", Objects.toString(s.getStartsAt(), null));
        m.put("endsAt", Objects.toString(s.getEndsAt(), null));
        m.put("proctoring", s.isProctoring());
        m.put("serverVision", s.isServerVision());
        m.put("scoringMode", Objects.toString(s.getScoringMode(), null));
        m.put("focus", Objects.toString(s.getFocus(), null));
        m.put("candidateSummaryVisible", s.isCandidateSummaryVisible());
        m.put("taskIds", s.getTaskIds());
        return m;
    }

    private static Object nullToEmpty(Object value) {
        return value == null ? "" : value;
    }
}
