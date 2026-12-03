package com.pair.domain.exam.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ExamSessionRepository;

/**
 * 회차 종료 처리의 한 단계를 짧은 트랜잭션 하나로 맡는다. 호출하는 쪽(AutoSubmitService)은 트랜잭션이 없어서,
 * 참가자 한 명의 행만 잠그고 끝나면 바로 놓는다 (회차 전원을 오래 잠가 응시자의 직접 제출·신호를 막지 않는다).
 * 응시자의 입장·제출 요청과 같은 행(lockById)을 잠가 서로 줄을 선다.
 */
@Service
@RequiredArgsConstructor
public class ParticipantCloseService {

    /** 참가자 한 명 처리 결과: submitted = 자동 제출 여부, pending = 마무리 대상 응시 수, failed = 그중 넘기지 못한 수 */
    public record Outcome(boolean submitted, int pending, int failed) {
        static final Outcome NONE = new Outcome(false, 0, 0);
    }

    private final ExamSessionRepository sessions;
    private final ExamParticipantRepository participants;
    private final AttemptSubmitService attempts;
    private final AttemptRegistryService registry;
    private final ParticipantProgressService progress;

    /** 시작했지만 제출하지 않은 과제를 자동 제출하고, 시작한 응시를 모두 채점으로 넘긴다 */
    @Transactional
    public Outcome autoSubmit(Long participantId, Instant now) {
        ExamParticipant p = participants.lockById(participantId).orElse(null);
        if (p == null) return Outcome.NONE;
        ParticipantProgressService.Progress pr = progress.of(p);
        if (!pr.started()) return Outcome.NONE;
        boolean submitted = false;
        if (!pr.finished()) {
            ExamEntryService.submitAll(attempts, registry, pr, now);
            submitted = true;
        }
        // 직접 제출했더라도 후속 질문 단계에서 시간이 끝났으면 채점이 시작되지 않는다. 빈 답으로 마무리해 채점으로 넘긴다
        List<String> toFinish = pr.records().stream().map(r -> String.valueOf(r.getId())).toList();
        return new Outcome(submitted, toFinish.size(), attempts.finishAll(toFinish));
    }

    /** 채점 단계에 가지 못한 응시(풀이 중이거나 후속 질문 단계)만 다시 채점으로 넘긴다 */
    @Transactional
    public Outcome rescue(Long participantId) {
        ExamParticipant p = participants.lockById(participantId).orElse(null);
        if (p == null) return Outcome.NONE;
        ParticipantProgressService.Progress pr = progress.of(p);
        if (!pr.started()) return Outcome.NONE;
        List<String> pending = new ArrayList<>();
        pr.records().stream()
                .filter(r -> r.getStatus() == AttemptStateDto.Status.SOLVING || r.getStatus() == AttemptStateDto.Status.FOLLOWUP)
                .forEach(r -> pending.add(String.valueOf(r.getId())));
        return new Outcome(false, pending.size(), attempts.finishAll(pending));
    }

    /** 회차를 닫는다. 이미 닫혔거나 없으면 아무것도 하지 않는다 */
    @Transactional
    public void closeSession(Long sessionId, Instant now) {
        sessions.findById(sessionId).filter(s -> s.getClosedAt() == null).ifPresent(s -> s.close(now));
    }

    /** 회차의 대상자 id (바깥에서 한 번 읽고, 한 명씩 처리한다) */
    @Transactional(readOnly = true)
    public List<Long> participantIds(Long sessionId) {
        return participants.findIdsBySessionId(sessionId);
    }
}
