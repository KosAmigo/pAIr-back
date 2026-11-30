package com.pair.domain.attempt.service;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 자가진단 풀이 시간: 응시 화면이 열려 보이는 동안만 센다. 화면은 보이는 동안 30초마다 신호를 보내고,
 * 신호 사이가 MAX_GAP 보다 길면(자리 비움·창 닫음·며칠 뒤 이어 풀기) 그 사이는 세지 않는다.
 * 실전 시험은 회차 종료 시각으로 따로 세므로 건드리지 않는다.
 */
@Service
public class AttemptActiveTimeService {

    /** 신호 간격(30초)의 세 배. 이보다 오래 끊기면 자리를 비운 것으로 본다 */
    static final Duration MAX_GAP = Duration.ofSeconds(90);

    private final AttemptRepository attempts;
    private final Clock clock;

    public AttemptActiveTimeService(AttemptRepository attempts, Clock clock) {
        this.attempts = attempts;
        this.clock = clock;
    }

    /** 화면 신호를 받고 지금까지 푼 시간을 돌려준다. 풀고 있는 자가진단 응시가 아니면 세지 않고 지금 값만 돌려준다 */
    @Transactional
    public long touch(long attemptId) {
        Attempt a = attempts.findById(attemptId).orElseThrow(() -> new NoSuchElementException("없는 응시입니다."));
        Instant now = clock.instant();
        if (counts(a)) a.touchActive(now, MAX_GAP);
        return elapsed(a, now);
    }

    /** 응시 화면에 보여 줄 지금까지 푼 시간(초) */
    @Transactional(readOnly = true)
    public long elapsed(long attemptId) {
        Attempt a = attempts.findById(attemptId).orElseThrow(() -> new NoSuchElementException("없는 응시입니다."));
        return elapsed(a, clock.instant());
    }

    private long elapsed(Attempt a, Instant now) {
        if (counts(a)) return a.activeElapsed(now, MAX_GAP);
        // 제출했거나 실전 응시는 예전처럼 시작부터 제출(또는 지금)까지
        Instant end = a.getSubmittedAt() != null ? a.getSubmittedAt() : now;
        return Duration.between(a.getStartedAt(), end).toSeconds();
    }

    /** 세는 응시: 자가진단이고 아직 제출 전 */
    private static boolean counts(Attempt a) {
        return a.getMode() == Attempt.Mode.SELF && a.getSubmittedAt() == null;
    }
}
