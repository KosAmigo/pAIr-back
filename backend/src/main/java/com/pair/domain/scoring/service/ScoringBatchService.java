package com.pair.domain.scoring.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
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
 * 상태는 DB 에 두어서 서버를 다시 켜거나 블루그린 배포로 두 대가 같이 돌아도 이어서 진행한다.
 *
 * <p>잠금: 작업은 조건부 UPDATE 한 번으로 임대(lease_until)해서 잡는다. 행 잠금을 쥔 채 외부 호출(배치 API, 샌드박스, LLM)을
 * 하지 않는다. 임대한 서버가 죽어도 lease 시각이 지나면 다른 서버가 이어받는다. 결과는 외부 호출이 끝난 뒤 짧은 저장으로 반영한다.
 *
 * <p>모으기: 한 단계에서 보낼 요청은 바로 배치로 만들지 않고 작업의 대기열(outbox)에 둔다. 일정 시간(collect-seconds)이 지나거나
 * 요청이 일정 개수(max-requests)에 이르면 모든 작업의 대기열을 회사·모델별로 합쳐 배치 하나로 보낸다.
 * 합친 요청의 custom_id 앞에는 작업 번호(j7_)를 붙여 결과를 작업별로 나눈다.
 *
 * <p>마감은 처음 접수한 시각 + wait-minutes 전체다. 넘으면 끝나지 않은 배치는 취소하고(다른 작업이 같이 쓰는 배치는 두고),
 * 받은 결과만 쓰고, 나머지는 바로 호출로 끝낸다. 배치 생성·상태 확인이 연속 3번(MAX_FAILURES) 실패하면 그 응시는 바로 채점한다.
 * 그것도 실패하면 응시를 ERROR 로 둔다.
 */
@Service
@ConditionalOnProperty(prefix = "pair.scoring.live-batch", name = "enabled", havingValue = "true")
@Slf4j
public class ScoringBatchService {

    static final int MAX_FAILURES = 3;
    /** 한 번에 진행하는 작업 수 (마지막 리포트 단계에 코드 실행이 있어 너무 크게 잡지 않는다) */
    private static final int PARALLEL = 4;
    /** 한 작업을 한 서버가 임대하는 길이. 이 안에 못 끝내고 죽어도 지나면 다른 서버가 이어받는다 */
    static final Duration LEASE = Duration.ofMinutes(15);
    private static final Pattern PREFIXED = Pattern.compile("^j\\d+_.*");

    private static final TypeReference<LinkedHashMap<String, String>> STRING_MAP = new TypeReference<>() {};
    private static final TypeReference<LinkedHashMap<String, BatchClient.Answer>> ANSWER_MAP = new TypeReference<>() {};
    private static final TypeReference<List<BatchCallService.Pending>> PENDING_LIST = new TypeReference<>() {};

    private final ScoringService scoring;
    private final ScoringBatchRepository jobs;
    private final ScoringResultRepository records;
    private final AttemptRepository attempts;
    private final ExamParticipantRepository participants;
    private final AttemptStateRepository store;
    private final BatchClient batch;
    private final ObjectMapper json;
    private final ScoringMetricsService metrics;
    private final TransactionTemplate isolatedTx;
    private final Duration wait;
    private final ExecutorService pool = Executors.newFixedThreadPool(PARALLEL, r -> {
        Thread t = new Thread(r, "scoring-batch");
        t.setDaemon(true);
        return t;
    });
    Clock clock = Clock.systemUTC();
    /** 요청을 모으는 시간(초). 0이면 모으지 않고 작업마다 바로 보낸다 */
    @Value("${pair.scoring.live-batch.collect-seconds:60}")
    int collectSeconds = 60;
    /** 대기열 요청이 이 개수에 이르면 시간을 기다리지 않고 보낸다 */
    @Value("${pair.scoring.live-batch.max-requests:400}")
    int maxRequests = 400;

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
        this.isolatedTx = new TransactionTemplate(tm);
        this.isolatedTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.wait = Duration.ofMinutes(Math.max(1, waitMinutes));
    }

    /** 한 번의 tick 안에서 같은 배치의 상태와 결과를 작업마다 다시 받지 않게 모아 둔다 */
    static final class Round {
        private final Map<String, BatchClient.Status> statuses = new ConcurrentHashMap<>();
        private final Map<String, Map<String, BatchClient.Answer>> results = new ConcurrentHashMap<>();
        private volatile List<ScoringBatch> open;

        BatchClient.Status status(BatchClient batch, String group, String id) {
            return statuses.computeIfAbsent(group + "|" + id, k -> BatchClient.statusGroup(batch, group, id));
        }

        Map<String, BatchClient.Answer> results(BatchClient batch, String group, String id, BatchClient.Status st) {
            return results.computeIfAbsent(group + "|" + id, k -> {
                Map<String, BatchClient.Answer> all = new LinkedHashMap<>();
                BatchClient.collect(batch, group, st, all);
                return all;
            });
        }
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
        Round round = new Round();
        try {
            flushOutboxes();
        } catch (RuntimeException e) {
            log.warn("배치 보내기 실패(다음에 다시 시도): {}", e.toString());
        }
        List<Callable<Void>> tasks = new ArrayList<>();
        for (Long id : ids) {
            tasks.add(() -> {
                try {
                    process(id, round);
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

    /** 작업을 임대로 잡은 서버만 진행한다(못 잡으면 건너뜀). 외부 호출은 트랜잭션 밖이고, 결과는 마지막에 짧게 저장한다. */
    void process(long jobId, Round round) {
        Instant now = clock.instant();
        if (jobs.claim(jobId, now, now.plus(LEASE)) == 0) return;
        ScoringBatch job = jobs.findById(jobId).orElse(null);
        if (job == null || !ScoringBatch.WAITING.equals(job.getStatus())) {
            jobs.release(jobId);
            return;
        }
        try {
            advance(job, round);
            saveAndRelease(job);
        } catch (OptimisticLockingFailureException e) {
            log.warn("임대를 잃어 이 서버의 결과를 버립니다(다른 서버가 이어받음): job={}", jobId);
        }
    }

    /** 최종 채점(결과 저장, 요약 호출)에 들어가기 전에 임대를 아직 내가 쥐고 있는지 본다. 잃었으면 중복 채점을 하지 않는다 */
    private void requireLease(ScoringBatch job) {
        if (jobs.owned(job.getId(), job.getVersion()) == 0) {
            throw new OptimisticLockingFailureException("배치 작업 임대를 잃었습니다: job=" + job.getId());
        }
    }

    private void saveAndRelease(ScoringBatch job) {
        job.releaseLease();
        jobs.save(job);
    }

    void advance(ScoringBatch job) {
        advance(job, new Round());
    }

    void advance(ScoringBatch job, Round round) {
        String attemptId = String.valueOf(job.getAttemptId());
        try {
            Instant now = clock.instant();
            if (job.getOutbox() != null) {
                if (now.isBefore(job.getDeadlineAt())) return; // 모으는 중: flushOutboxes 가 보낸다
                job.clearOutbox();
            }
            Map<String, String> sent = read(job.getBatches(), STRING_MAP);
            Map<String, BatchClient.Answer> known = read(job.getKnown(), ANSWER_MAP);
            if (!sent.isEmpty()) {
                Map<String, BatchClient.Status> statuses = new LinkedHashMap<>();
                boolean allDone = true;
                for (var e : sent.entrySet()) {
                    BatchClient.Status st = round.status(batch, e.getKey(), e.getValue());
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
                        cancelIfUnshared(round, job, e.getKey(), sent.get(e.getKey()));
                        continue;
                    }
                    take(job, round.results(batch, e.getKey(), sent.get(e.getKey()), e.getValue()), known);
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
            job.queued(job.getRound() + 1, write(pending), now);
            log.info("배치 {}단계 요청 {}건을 대기열에 둠: attempt={}", job.getRound(), pending.size(), attemptId);
        } catch (OptimisticLockingFailureException e) {
            throw e;
        } catch (RuntimeException e) {
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            int n = job.failedOnce(msg);
            log.warn("배치 채점 진행 실패 {}/{}: attempt={} {}", n, MAX_FAILURES, attemptId, msg);
            if (n >= MAX_FAILURES) goLive(job, e);
        }
    }

    /** 합친 배치의 결과에서 이 작업의 것만 꺼낸다(custom_id 앞의 작업 번호를 뗀다). 번호가 없는 옛 배치의 결과는 그대로 쓴다 */
    private void take(ScoringBatch job, Map<String, BatchClient.Answer> results, Map<String, BatchClient.Answer> known) {
        String prefix = prefix(job.getId());
        results.forEach((k, v) -> {
            if (k.startsWith(prefix)) known.put(k.substring(prefix.length()), v);
            else if (!PREFIXED.matcher(k).matches()) known.put(k, v);
        });
    }

    private static String prefix(Long jobId) {
        return "j" + jobId + "_";
    }

    /**
     * 대기열의 요청을 모아 배치로 보낸다. 가장 오래 기다린 작업이 collect-seconds 를 넘었거나, 요청이 max-requests 에 이르렀거나,
     * 어떤 작업의 마감이 그 시간 안에 다가오면 보낸다. 작업을 임대로 잡은 것만 보낸다.
     */
    void flushOutboxes() {
        Instant now = clock.instant();
        List<ScoringBatch> queued = new ArrayList<>(jobs.queued(now));
        queued.removeIf(j -> !now.isBefore(j.getDeadlineAt())); // 마감이 지난 작업은 advance 가 바로 호출로 끝낸다
        if (queued.isEmpty()) return;
        int total = 0;
        boolean due = false;
        Duration collect = Duration.ofSeconds(Math.max(0, collectSeconds));
        for (ScoringBatch j : queued) {
            total += read(j.getOutbox(), PENDING_LIST).size();
            if (!j.getOutboxAt().plus(collect).isAfter(now) || !j.getDeadlineAt().minus(collect).isAfter(now)) due = true;
        }
        if (!due && total < maxRequests) return;
        Map<Long, ScoringBatch> mine = new LinkedHashMap<>();
        for (ScoringBatch j : queued) {
            if (jobs.claim(j.getId(), now, now.plus(LEASE)) == 1) mine.put(j.getId(), jobs.findById(j.getId()).orElse(j)); // 임대가 올린 version 으로 다시 읽는다
        }
        if (mine.isEmpty()) return;
        Map<String, List<BatchClient.Req>> groups = new LinkedHashMap<>();
        Map<Long, Set<String>> groupsOfJob = new LinkedHashMap<>();
        for (ScoringBatch j : mine.values()) {
            for (BatchCallService.Pending p : read(j.getOutbox(), PENDING_LIST)) {
                String g = BatchClient.groupOf(p.kind(), p.model());
                groups.computeIfAbsent(g, k -> new ArrayList<>()).add(new BatchClient.Req(prefix(j.getId()) + p.customId(), p.body()));
                groupsOfJob.computeIfAbsent(j.getId(), k -> new LinkedHashSet<>()).add(g);
            }
        }
        Map<String, String> ids = new LinkedHashMap<>();
        try {
            for (var e : groups.entrySet()) ids.put(e.getKey(), BatchClient.createGroup(batch, e.getKey(), e.getValue()));
        } catch (RuntimeException e) {
            ids.forEach(this::cancel); // 일부만 만들어졌으면 취소해서 고아 배치를 남기지 않는다
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            for (ScoringBatch j : mine.values()) {
                int n = j.failedOnce(msg);
                log.warn("배치 만들기 실패 {}/{}: attempt={} {}", n, MAX_FAILURES, j.getAttemptId(), msg);
                if (n >= MAX_FAILURES) {
                    j.clearOutbox();
                    goLive(j, e);
                }
                saveAndRelease(j);
            }
            return;
        }
        log.info("배치 {}개로 작업 {}건의 요청 {}건을 한 번에 보냄 {}", ids.size(), mine.size(), groups.values().stream().mapToInt(List::size).sum(), ids);
        for (ScoringBatch j : mine.values()) {
            Map<String, String> own = new LinkedHashMap<>();
            for (String g : groupsOfJob.getOrDefault(j.getId(), Set.of())) own.put(g, ids.get(g));
            j.flushed(write(own));
            try {
                saveAndRelease(j);
            } catch (OptimisticLockingFailureException e) {
                log.warn("임대를 잃어 보낸 배치 기록을 버립니다: job={}", j.getId());
            }
        }
    }

    /** 배치 결과 문제로 실패하면 바로 채점으로 되돌린다. */
    private void finish(ScoringBatch job, Map<String, BatchClient.Answer> known) {
        String attemptId = String.valueOf(job.getAttemptId());
        String mode = job.isFallback() ? "batch+fallback" : "batch";
        try {
            requireLease(job);
            BatchCallService calls = new BatchCallService("u0", known, new ArrayList<>(), true, batch, scoring,
                    job.isFallback() ? scoring.live() : null);
            scoring.scoreWith(job.getScoringId(), attemptId, calls, mode, isolated());
            job.done(clock.instant());
            ended(job, job.isFallback() ? "fallback" : "batch");
        } catch (OptimisticLockingFailureException e) {
            throw e;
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
        read(job.getBatches(), STRING_MAP).forEach((g, id) -> cancelIfUnshared(null, job, g, id));
        try {
            requireLease(job);
            scoring.scoreWith(job.getScoringId(), String.valueOf(job.getAttemptId()), scoring.live(), "live", isolated());
            job.done(clock.instant());
            ended(job, "live");
            job.noteError("배치 대신 바로 채점함: " + cause.getMessage());
        } catch (OptimisticLockingFailureException e) {
            throw e;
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

    /** 저장 단계를 따로 트랜잭션으로 돌린다: 저장이 실패해도 작업 상태 갱신이 롤백되지 않게 */
    private Consumer<Runnable> isolated() {
        return save -> isolatedTx.executeWithoutResult(s -> save.run());
    }

    /** 다른 열린 작업이 같은 배치를 기다리고 있으면 취소하지 않는다(합친 배치) */
    private void cancelIfUnshared(Round round, ScoringBatch job, String group, String id) {
        List<ScoringBatch> open = round != null && round.open != null ? round.open : jobs.open();
        if (round != null) round.open = open;
        boolean shared = open.stream().anyMatch(o -> !o.getId().equals(job.getId()) && o.getBatches() != null && o.getBatches().contains("\"" + id + "\""));
        if (!shared) cancel(group, id);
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
            return json.readValue(text == null || text.isBlank() ? (type == PENDING_LIST ? "[]" : "{}") : text, type);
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
