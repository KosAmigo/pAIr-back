package com.pair.domain.scoring.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.scoring.entity.Scoring;
import com.pair.domain.scoring.repository.ScoringBatchRepository;
import com.pair.domain.scoring.repository.ScoringRepository;
import com.pair.domain.scoring.repository.ScoringResultRepository;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 끊긴 채점 복구. 1분마다(ShedLock 으로 env 마다 한 서버만) 다시 채점에 맡긴다:
 * 1) 생존 신호(heartbeat)가 2분 넘게 끊긴 채점(RUNNING): 채점하던 서버가 죽은 것이다. ERROR 로 닫고 그 응시를 바로 맡긴다.
 * 2) 맡은 곳이 없는 SCORING 응시: RUNNING 채점이 없고, 5분 동안 채점을 시작한 적도 없는 응시(서버를 끌 때 대기열에서 버린 것,
 *    채점 큐를 켜기 전 데이터 등). 다른 서버의 대기열에서 차례를 기다리는 중일 수 있어 5분을 기다린다.
 * 예전에는 서버를 켤 때 SCORING 응시를 모두 끊긴 것으로 봤는데, 서버 두 대가 겹쳐 돌면(블루그린) 살아 있는 서버의 채점을
 * 다시 채점해 AI 비용이 두 번 들었다. 지금은 살아 있는 채점은 생존 신호로 구분하고, 같은 응시를 두 번 맡겨도
 * 채점은 맡기(ScoringResultRepository.claim)에서 한 번만 돈다.
 * 24시간 채점 한도를 넘은 응시는 다시 맡기지 않고 ERROR 로 둔다(복구가 반복돼도 비용이 늘지 않게).
 * 실전 시험 배치 채점 중(scoring_batches WAITING)인 응시는 건드리지 않는다. 배치 서비스가 DB 상태로 마감·대체 채점까지 이어 간다.
 */
@Service
public class ScoringRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(ScoringRecoveryService.class);
    private static final Duration WINDOW = Duration.ofDays(1);
    /** 맡은 곳 없는 SCORING 응시를 다시 맡기기까지 기다리는 시간 */
    static final Duration ORPHAN_AFTER = Duration.ofMinutes(5);
    static final String OVER_LIMIT = "채점이 끊겼지만 24시간 채점 한도를 넘어 자동으로 다시 채점하지 않습니다";

    private final AttemptRepository attempts;
    private final ScoringRepository scorings;
    private final ScoringBatchRepository batches;
    private final ScoringService scoring;
    private final Clock clock;
    private final int maxPerDay;
    private final boolean enabled;

    public ScoringRecoveryService(AttemptRepository attempts, ScoringRepository scorings, ScoringBatchRepository batches,
            ScoringService scoring, Clock clock,
            @Value("${pair.rescore.max-per-day:10}") int maxPerDay,
            @Value("${pair.scoring.recovery-enabled:true}") boolean enabled) {
        this.attempts = attempts;
        this.scorings = scorings;
        this.batches = batches;
        this.scoring = scoring;
        this.clock = clock;
        this.maxPerDay = maxPerDay;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    @SchedulerLock(name = "scoringRecovery", lockAtMostFor = "PT5M", lockAtLeastFor = "PT50S")
    public void scheduled() {
        if (!enabled) return;
        try {
            recover();
        } catch (RuntimeException e) {
            // 복구를 못 해도 다음 주기에 다시 한다. 남은 응시는 관리자가 다시 채점할 수도 있다
            log.error("끊긴 채점을 복구하지 못했습니다", e);
        }
    }

    /** @return 다시 채점에 맡긴 응시 수 */
    public int recover() {
        Instant now = clock.instant();
        Instant staleLimit = now.minus(ScoringService.STALE_AFTER);
        // 1) 생존 신호가 끊긴 채점을 닫는다. 조건부 UPDATE 라 다른 서버(다른 env)와 겹쳐도 한 곳만 닫는다
        Set<Long> interrupted = new LinkedHashSet<>();
        for (Scoring s : scorings.findStaleRunning(staleLimit)) {
            if (scorings.closeStale(s.getId(), staleLimit, ScoringResultRepository.STALE, now) == 1) {
                interrupted.add(s.getAttemptId());
                log.warn("채점 생존 신호가 끊겨 닫았습니다: scoringId={} attemptId={} worker={}", s.getId(), s.getAttemptId(), s.getWorkerId());
            }
        }

        // 2) 맡은 곳이 없는 SCORING 응시를 고른다
        List<Long> waiting = attempts.findIdsByStatus(AttemptStateDto.Status.SCORING);
        if (waiting.isEmpty()) return 0;
        Set<Long> running = scorings.findByAttemptIdInAndStatus(waiting, "RUNNING").stream()
                .map(Scoring::getAttemptId).collect(Collectors.toSet());
        running.addAll(batches.findOpenAttemptIds(waiting)); // 배치 채점 중
        Instant orphanLimit = now.minus(ORPHAN_AFTER);
        Set<Long> settled = new HashSet<>(attempts.findIdsByStatusSettledBefore(AttemptStateDto.Status.SCORING, orphanLimit));
        Set<Long> recentlyStarted = new HashSet<>(scorings.findAttemptIdsStartedSince(waiting, orphanLimit));

        int resumed = 0;
        for (Long id : waiting) {
            if (running.contains(id)) continue; // 살아 있는 채점이 있다
            boolean orphan = settled.contains(id) && !recentlyStarted.contains(id);
            if (!interrupted.contains(id) && !orphan) continue;
            if (scorings.countByAttemptIdAndStartedAtAfter(id, now.minus(WINDOW)) >= maxPerDay) {
                scoring.markFailed(String.valueOf(id), new IllegalStateException(OVER_LIMIT));
                log.warn("채점 한도를 넘어 ERROR 로 둡니다: attemptId={}", id);
                continue;
            }
            scoring.scoreAsync(String.valueOf(id));
            resumed++;
        }
        if (resumed > 0) log.info("끊긴 채점 {}건을 다시 채점에 맡겼습니다", resumed);
        return resumed;
    }
}
