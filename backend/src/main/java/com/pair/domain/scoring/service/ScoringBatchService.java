package com.pair.domain.scoring.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.scoring.entity.ScoringBatch;
import com.pair.domain.scoring.repository.ScoringBatchRepository;
import com.pair.domain.scoring.repository.ScoringResultRepository;
import com.pair.infra.ai.BatchClient;

/**
 * 실전 시험(LIVE) 채점을 Batch API(50% 할인)로 보낸다. pair.scoring.live-batch.enabled=true 일 때만 켜진다.
 *
 * <p>응시 하나 = 작업 하나(scoring_batches). 진행 순서는 채점 툴의 배치 채점(GraderService)과 같다.
 * 상태는 DB 에 두어서 서버를 다시 켜거나 블루그린 배포로 두 대가 같이 돌아도 이어서 진행한다
 * (한 작업은 행 잠금 FOR UPDATE SKIP LOCKED 으로 한 서버만 잡는다).
 *
 * <p>마감은 처음 접수한 시각 + wait-minutes 전체다. 넘으면 끝나지 않은 배치는 취소하고, 받은 결과만 쓰고, 나머지는 바로 호출로 끝낸다.
 * 배치 생성·상태 확인이 연속 3번(MAX_FAILURES) 실패하면 그 응시는 바로 채점한다. 그것도 실패하면 응시를 ERROR 로 둔다.
 */
@Service
@ConditionalOnProperty(prefix = "pair.scoring.live-batch", name = "enabled", havingValue = "true")
@Slf4j
public class ScoringBatchService {

    static final int MAX_FAILURES = 3;
    /** 한 번에 진행하는 작업 수 (마지막 리포트 단계에 코드 실행이 있어 너무 크게 잡지 않는다) */
    private static final int PARALLEL = 4;

    private static final TypeReference<LinkedHashMap<String, String>> STRING_MAP = new TypeReference<>() {};
    private static final TypeReference<LinkedHashMap<String, BatchClient.Answer>> ANSWER_MAP = new TypeReference<>() {};

    private final ScoringService scoring;
    private final ScoringBatchRepository jobs;
    private final ScoringResultRepository records;
    private final AttemptRepository attempts;
    private final ExamParticipantRepository participants;
    private final AttemptStateRepository store;
    private final BatchClient batch;
    private final ObjectMapper json;
    private final ScoringMetricsService metrics;
    private final TransactionTemplate lockTx;
    private final TransactionTemplate isolatedTx;
    private final Duration wait;
    private final ExecutorService pool = Executors.newFixedThreadPool(PARALLEL, r -> {
        Thread t = new Thread(r, "scoring-batch");
        t.setDaemon(true);
        return t;
    });
    Clock clock = Clock.systemUTC();

    public ScoringBatchService(ScoringService scoring, ScoringBatchRepository jobs, ScoringResultRepository records,
                               AttemptRepository attempts, ExamParticipantRepository participants, AttemptStateRepository store, BatchClient batch, ObjectMapper json,
                               ScoringMetricsService metrics, PlatformTransactionManager tm,
                               @Value("${pair.scoring.live-batch.wait-minutes:30}") int waitMinutes) {
        this.scoring = scoring;
        this.jobs = jobs;
        this.records = records;
        this.attempts = attempts;
        this.participants = participants;
        this.store = store;
        this.batch = batch;
        this.json = json;
        this.metrics = metrics;
        this.lockTx = new TransactionTemplate(tm);
        this.isolatedTx = new TransactionTemplate(tm);
        this.isolatedTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.wait = Duration.ofMinutes(Math.max(1, waitMinutes));
    }

    /** LIVE 응시이고 그 회차의 채점 방식이 BATCH 일 때만 (IMMEDIATE 회차는 바로 채점) */
    public boolean accepts(String attemptId) {
        return attempts.findById(Long.parseLong(attemptId))
                .filter(a -> a.getMode() == Attempt.Mode.LIVE)
                .map(a -> a.getParticipantId() == null
                        || participants.findScoringModeByParticipantId(a.getParticipantId())
                                .map(m -> m == ExamSession.ScoringMode.BATCH).orElse(true))
                .orElse(false);
    }

    /** 같은 응시에 열린 작업이 이미 있으면 새로 만들지 않는다. */
    public void start(String attemptId) {
        long id = Long.parseLong(attemptId);
        if (jobs.existsByAttemptIdAndStatus(id, ScoringBatch.WAITING)) {
            log.info("이미 배치 채점 중인 응시입니다: {}", attemptId);
            return;
        }
        long scoringId = records.start(id, scoring.defaultOptions().version());
        Instant now = clock.instant();
        try {
            jobs.save(new ScoringBatch(id, scoringId, now, now.plus(wait)));
            log.info("배치 채점 접수: attempt={} 마감 {}분", attemptId, wait.toMinutes());
        } catch (DataIntegrityViolationException e) { // 동시에 접수돼 다른 서버가 먼저 만들었다
            records.fail(scoringId, "같은 응시의 배치 작업이 이미 있습니다");
        }
    }

    @Scheduled(fixedDelayString = "${pair.scoring.live-batch.poll-interval-ms:20000}", initialDelay = 30_000)
    public void tick() {
        List<Long> ids = jobs.openIds();
        if (ids.isEmpty()) return;
        List<Callable<Void>> tasks = new ArrayList<>();
        for (Long id : ids) {
            tasks.add(() -> {
                try {
                    advanceLocked(id);
                } catch (RuntimeException e) {
                    log.warn("배치 채점 진행 실패(다음에 다시 시도): job={} {}", id, e.toString());
                }
                return null;
            });
        }
        try {
            for (Future<Void> f : pool.invokeAll(tasks)) f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException e) {
            log.warn("배치 채점 진행 중 오류: {}", e.toString());
        }
    }

    /** 다른 서버가 잡은 작업은 건너뛴다. */
    void advanceLocked(long jobId) {
        lockTx.executeWithoutResult(s -> jobs.lockOpen(jobId).ifPresent(this::advance));
    }

    void advance(ScoringBatch job) {
        String attemptId = String.valueOf(job.getAttemptId());
        List<String[]> created = new ArrayList<>();
        try {
            Instant now = clock.instant();
            Map<String, String> sent = read(job.getBatches(), STRING_MAP);
            Map<String, BatchClient.Answer> known = read(job.getKnown(), ANSWER_MAP);
            if (!sent.isEmpty()) {
                Map<String, BatchClient.Status> statuses = new LinkedHashMap<>();
                boolean allDone = true;
                for (var e : sent.entrySet()) {
                    BatchClient.Status st = BatchClient.statusGroup(batch, e.getKey(), e.getValue());
                    statuses.put(e.getKey(), st);
                    allDone &= st.done();
                }
                boolean timedOut = !allDone && !now.isBefore(job.getDeadlineAt());
                if (!allDone && !timedOut) {
                    job.sent(job.getRound(), job.getBatches()); // 확인은 성공했으니 연속 실패만 지운다
                    return;
                }
                for (var e : statuses.entrySet()) {
                    if (!e.getValue().done()) {
                        cancel(e.getKey(), sent.get(e.getKey()));
                        continue;
                    }
                    BatchClient.collect(batch, e.getKey(), e.getValue(), known);
                }
                if (timedOut) {
                    log.info("배치 마감 {} 초과, 남은 호출은 바로 호출로: attempt={}", job.getDeadlineAt(), attemptId);
                    job.fallbackToLive(write(known));
                    finish(job, known);
                    return;
                }
                job.collected(write(known));
            }
            if (!now.isBefore(job.getDeadlineAt())) {
                job.fallbackToLive(write(known));
                finish(job, known);
                return;
            }
            // 에이전트는 요청을 모으는 단계에서 막힌다
            List<BatchCallService.Pending> pending = new ArrayList<>();
            scoring.evaluate(store, attemptId, scoring.defaultOptions(), new BatchCallService("u0", known, pending, false, batch, scoring));
            pending.removeIf(p -> known.containsKey(p.customId()));
            if (pending.isEmpty()) {
                finish(job, known);
                return;
            }
            Map<String, List<BatchClient.Req>> groups = new LinkedHashMap<>();
            for (BatchCallService.Pending p : pending) {
                String g = BatchClient.groupOf(p.kind(), p.model());
                groups.computeIfAbsent(g, k -> new ArrayList<>()).add(new BatchClient.Req(p.customId(), p.body()));
            }
            Map<String, String> newSent = new LinkedHashMap<>();
            for (var e : groups.entrySet()) {
                String bid = BatchClient.createGroup(batch, e.getKey(), e.getValue());
                newSent.put(e.getKey(), bid);
                created.add(new String[] {e.getKey(), bid});
            }
            job.sent(job.getRound() + 1, write(newSent));
            log.info("배치 {}단계 보냄: attempt={} {}", job.getRound(), attemptId, newSent);
        } catch (RuntimeException e) {
            // 일부만 만들어졌으면 취소해서 고아 배치를 남기지 않는다
            for (String[] c : created) cancel(c[0], c[1]);
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            int n = job.failedOnce(msg);
            log.warn("배치 채점 진행 실패 {}/{}: attempt={} {}", n, MAX_FAILURES, attemptId, msg);
            if (n >= MAX_FAILURES) goLive(job, e);
        }
    }

    /** 배치 결과 문제로 실패하면 바로 채점으로 되돌린다. */
    private void finish(ScoringBatch job, Map<String, BatchClient.Answer> known) {
        String attemptId = String.valueOf(job.getAttemptId());
        String mode = job.isFallback() ? "batch+fallback" : "batch";
        try {
            BatchCallService calls = new BatchCallService("u0", known, new ArrayList<>(), true, batch, scoring,
                    job.isFallback() ? scoring.live() : null);
            scoring.scoreWith(job.getScoringId(), attemptId, calls, mode, isolated());
            job.done(clock.instant());
            ended(job, job.isFallback() ? "fallback" : "batch");
        } catch (RuntimeException e) {
            if (job.isFallback()) {
                giveUp(job, e);
            } else {
                log.warn("배치 결과로 리포트를 만들지 못해 바로 채점합니다: attempt={} {}", attemptId, e.toString());
                goLive(job, e);
            }
        }
    }

    /** 배치를 버리고 바로 호출로 채점한다. 이것도 실패하면 응시를 ERROR 로 둔다. */
    private void goLive(ScoringBatch job, RuntimeException cause) {
        read(job.getBatches(), STRING_MAP).forEach(this::cancel);
        try {
            scoring.scoreWith(job.getScoringId(), String.valueOf(job.getAttemptId()), scoring.live(), "live", isolated());
            job.done(clock.instant());
            ended(job, "live");
            job.noteError("배치 대신 바로 채점함: " + cause.getMessage());
        } catch (RuntimeException e) {
            giveUp(job, e);
        }
    }

    private void giveUp(ScoringBatch job, RuntimeException e) {
        String msg = e.getMessage() == null ? e.toString() : e.getMessage();
        log.error("배치 채점 실패: attempt={} {}", job.getAttemptId(), msg);
        job.fail(msg, clock.instant());
        ended(job, "failed");
        scoring.markFailed(String.valueOf(job.getAttemptId()), e);
    }

    /** 작업이 끝난 방식과 접수부터 걸린 시간을 지표로 남긴다 */
    private void ended(ScoringBatch job, String outcome) {
        metrics.batchFinished(outcome, Duration.between(job.getAcceptedAt(), clock.instant()));
    }

    /** 저장 단계를 바깥(행 잠금) 트랜잭션과 따로 돌린다: 저장이 실패해도 작업 상태 갱신이 롤백되지 않게 */
    private Consumer<Runnable> isolated() {
        return save -> isolatedTx.executeWithoutResult(s -> save.run());
    }

    private void cancel(String group, String id) {
        try {
            BatchClient.cancelGroup(batch, group, id);
        } catch (RuntimeException ex) {
            log.warn("배치 취소 실패: {} {}", id, ex.getMessage());
        }
    }

    private <T> T read(String text, TypeReference<T> type) {
        try {
            return json.readValue(text == null || text.isBlank() ? "{}" : text, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("배치 작업 상태를 읽지 못했습니다: " + e.getMessage(), e);
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
