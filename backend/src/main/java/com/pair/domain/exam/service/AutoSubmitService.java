package com.pair.domain.exam.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import com.pair.domain.exam.exception.ExamSessionNotFoundException;
import com.pair.domain.exam.exception.ExamSessionStateException;
import java.util.concurrent.ConcurrentHashMap;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.attempt.service.AttemptDeadlineService;
import com.pair.domain.exam.dto.ExamSessionClosedDto;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamSessionRepository;

/**
 * 종료 시각 + 유예(AttemptDeadlineService.GRACE)가 지난 회차를 닫는다. 유예 동안은 화면의 마지막 저장을 받는다: 시작했지만 아직 제출하지 않은 과제를 전원 자동 제출.
 * 시작하지 않은 대상자는 미응시로 남긴다.
 * 회차마다, 그 안에서는 대상자 한 명마다 트랜잭션을 따로 잡아서, 한 회차나 한 명이 실패해도 나머지는 계속한다.
 * 응시를 채점으로 넘기지 못한 건이 있으면 회차를 닫지 않고 간격을 늘려 가며(2초, 4초, ... 최대 30초) 다시 시도한다.
 * MAX_FAILED_ROUNDS 번 실패하면 같은 응시를 계속 두드리지 않도록 포기하고 닫으며, 오류 로그로 남긴다.
 * 재시도 상태는 서버 메모리에만 둔다 (서버를 다시 켜면 처음부터 다시 센다).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class AutoSubmitService {
    /** 응시를 채점으로 넘기지 못한 채 회차를 다시 시도하는 최대 횟수 (이 횟수째 실패하면 포기하고 닫는다) */
    public static final int MAX_FAILED_ROUNDS = 5;
    /** 지표 이름(서버 현황 화면이 읽는다). 유예(10초)가 끝난 때부터 회차를 닫기까지 걸린 시간 */
    public static final String LAG_METRIC = "pair_exam_auto_submit_lag_seconds";
    /** 자동 제출한 응시자 수(result=submitted)와 못 넘긴 응시 수(result=failed) */
    public static final String COUNT_METRIC = "pair_exam_auto_submit_total";
    static final Duration BASE_BACKOFF = Duration.ofSeconds(2);
    public static final Duration MAX_BACKOFF = Duration.ofSeconds(30);
    /** 일찍 닫힌 회차의 남은 응시를 찾을 때 거슬러 올라가는 기간(오래된 회차까지 매번 훑지 않는다) */
    static final Duration EARLY_CLOSE_LOOKBACK = Duration.ofDays(7);

    private record Retry(int failedRounds, Instant nextAt) {
    }

    /** 복구 결과: pending = 채점 단계에 못 간 응시 수, failed = 그중 이번에도 넘기지 못한 수 */
    public record RescueResult(int pending, int failed) {
    }

    /** 마무리에 실패해 다시 시도를 기다리는 회차 */
    private final Map<Long, Retry> retries = new ConcurrentHashMap<>();

    /** 일찍 닫힌 뒤 마무리를 포기한 회차(이미 닫혀 있어 닫힘 표시로 거를 수 없으니 메모리에 둔다. 담당자 복구가 다시 연다) */
    private final Set<Long> abandoned = ConcurrentHashMap.newKeySet();

    private final ExamSessionRepository sessions;
    private final ParticipantCloseService steps;
    private final ParticipantProgressService progress;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    /** 못 넘긴 응시가 있어 다시 시도를 기다리는 회차 수 */
    public int retryingSessions() {
        return retries.size();
    }

    @Transactional(readOnly = true)
    public List<Long> dueSessionIds() {
        Instant now = clock.instant();
        Instant cutoff = now.minus(AttemptDeadlineService.GRACE);
        // 전원 제출로 일찍 닫힌 회차도, 종료 시각 뒤에 후속 질문 단계에 남은 응시가 있으면 마무리 대상이다
        return Stream.concat(
                        sessions.findByEndsAtLessThanEqualAndClosedAtIsNullAndCanceledAtIsNull(cutoff).stream(),
                        sessions.findClosedEarlyWithUnfinishedAttempts(cutoff, now.minus(EARLY_CLOSE_LOOKBACK)).stream())
                .map(ExamSession::getId)
                .filter(id -> !abandoned.contains(id))
                .filter(id -> {
                    Retry r = retries.get(id);
                    return r == null || !now.isBefore(r.nextAt());
                })
                .toList();
    }

    /**
     * 트랜잭션은 잡지 않는다. 대상자 id 만 읽고, 한 명씩 그 행만 잠그는 짧은 트랜잭션(ParticipantCloseService)으로 처리한다.
     * 한 명이 실패해도 나머지는 계속하고, 모두 넘겼을 때만 회차를 닫는다.
     * @return 자동 제출한 응시자 수
     */
    public int close(Long sessionId) {
        Instant now = clock.instant();
        ExamSession s = sessions.findById(sessionId).orElse(null);
        if (s == null || s.getCanceledAt() != null || s.phase(now) != ExamSession.Phase.ENDED
                || now.isBefore(s.getEndsAt().plus(AttemptDeadlineService.GRACE))) return 0;
        // 전원 제출로 일찍 닫힌 회차: 이미 닫혀 있으니 닫기와 종료 이벤트는 다시 하지 않고, 후속 질문 단계에 남은 응시만 마무리한다
        boolean alreadyClosed = s.getClosedAt() != null;

        int submitted = 0;
        int failed = 0;
        for (Long participantId : steps.participantIds(sessionId)) {
            try {
                ParticipantCloseService.Outcome o = steps.autoSubmit(participantId, now);
                if (o.submitted()) submitted++;
                failed += o.failed();
            } catch (RuntimeException e) {
                failed++;
                log.error("회차 {} 종료: 대상자 {} 처리 실패", sessionId, participantId, e);
            }
        }
        Metrics.counter(COUNT_METRIC, "result", "submitted").increment(submitted);
        if (failed > 0) Metrics.counter(COUNT_METRIC, "result", "failed").increment(failed);
        if (failed > 0) {
            int rounds = retries.containsKey(sessionId) ? retries.get(sessionId).failedRounds() + 1 : 1;
            if (rounds < MAX_FAILED_ROUNDS) {
                Duration wait = backoff(rounds);
                retries.put(sessionId, new Retry(rounds, now.plus(wait)));
                log.warn("회차 {} 종료: 응시 {}건을 채점으로 넘기지 못했습니다. {}초 뒤 다시 시도합니다 ({}/{})",
                        sessionId, failed, wait.toSeconds(), rounds, MAX_FAILED_ROUNDS);
                return submitted; // 닫지 않는다
            }
            log.error("회차 {} 종료: 응시 {}건을 {}번 시도하고도 채점으로 넘기지 못해 포기하고 닫습니다. 직접 확인이 필요합니다",
                    sessionId, failed, MAX_FAILED_ROUNDS);
            if (alreadyClosed) abandoned.add(sessionId);
        }
        if (alreadyClosed) {
            retries.remove(sessionId);
            log.info("회차 {} 마무리: 일찍 닫힌 회차의 남은 응시를 넘겼습니다 (자동 제출 {}명)", sessionId, submitted);
            return submitted;
        }
        closeAndAnnounce(sessionId, now);
        long lagMs = Duration.between(s.getEndsAt(), now).toMillis();
        Duration afterGrace = Duration.between(s.getEndsAt().plus(AttemptDeadlineService.GRACE), clock.instant());
        Timer.builder(LAG_METRIC).description("자동 제출: 유예가 끝난 때부터 회차를 닫기까지").register(Metrics.globalRegistry)
                .record(afterGrace.isNegative() ? Duration.ZERO : afterGrace);
        log.info("회차 {} 종료: 자동 제출 {}명, 종료 시각 대비 {}ms 뒤 처리", sessionId, submitted, lagMs);
        return submitted;
    }

    /** 모든 초대 응시자가 제출하면 예정 종료 시각 전이라도 회차를 닫는다. */
    public int closeWhenAllSubmitted() {
        Instant now = clock.instant();
        int closed = 0;
        for (ExamSession s : sessions.findByStartsAtLessThanEqualAndEndsAtAfterAndClosedAtIsNullAndCanceledAtIsNull(now, now)) {
            if (!progress.allSubmitted(s.getId())) continue;
            closeAndAnnounce(s.getId(), now);
            closed++;
            log.info("회차 {} 종료: 모든 대상자 제출 완료", s.getId());
        }
        return closed;
    }

    /**
     * 종료된 회차에서 채점 단계에 가지 못한 응시(풀이 중이거나 후속 질문 단계)를 다시 채점으로 넘긴다.
     * 자동 제출이 포기하고 닫은 응시를 담당자가 콘솔에서 되살릴 때 쓴다. 이미 채점 단계인 응시는 건드리지 않아 여러 번 불러도 안전하다.
     * 모두 넘겼는데 아직 닫히지 않은 회차면 이때 닫는다. close 와 같이 대상자 한 명씩 짧은 트랜잭션으로 처리한다.
     */
    public RescueResult rescue(Long sessionId) {
        Instant now = clock.instant();
        ExamSession s = sessions.findById(sessionId).orElseThrow(() -> new ExamSessionNotFoundException("회차를 찾을 수 없습니다."));
        if (s.getCanceledAt() != null || s.phase(now) != ExamSession.Phase.ENDED) {
            throw new ExamSessionStateException("종료된 회차에서만 멈춘 응시를 다시 넘길 수 있습니다.");
        }
        int pending = 0;
        int failed = 0;
        for (Long participantId : steps.participantIds(sessionId)) {
            try {
                ParticipantCloseService.Outcome o = steps.rescue(participantId);
                pending += o.pending();
                failed += o.failed();
            } catch (RuntimeException e) {
                pending++;
                failed++;
                log.error("회차 {} 복구: 대상자 {} 처리 실패", sessionId, participantId, e);
            }
        }
        retries.remove(sessionId);
        abandoned.remove(sessionId);
        if (failed == 0 && s.getClosedAt() == null) closeAndAnnounce(sessionId, now);
        log.info("회차 {} 복구: 멈춘 응시 {}건 중 {}건을 넘기지 못했습니다", sessionId, pending, failed);
        return new RescueResult(pending, failed);
    }

    /** 회차를 닫고 재시도 기록을 지운 뒤 종료 이벤트를 보낸다(과제 자동 은퇴 같은 구독자가 받는다). 회차를 닫는 모든 길이 이것을 쓴다 */
    private void closeAndAnnounce(Long sessionId, Instant now) {
        retries.remove(sessionId);
        steps.closeSession(sessionId, now);
        events.publishEvent(new ExamSessionClosedDto(sessionId));
    }

    /** 실패 횟수에 따른 대기 시간: 2초, 4초, 8초, ... 최대 30초 */
    private static Duration backoff(int failedRounds) {
        long seconds = BASE_BACKOFF.toSeconds() << Math.min(failedRounds - 1, 10);
        return Duration.ofSeconds(Math.min(seconds, MAX_BACKOFF.toSeconds()));
    }
}
