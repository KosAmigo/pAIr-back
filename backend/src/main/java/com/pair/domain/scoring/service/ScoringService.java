package com.pair.domain.scoring.service;

import com.pair.domain.scoring.repository.ScoringResultRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.pair.infra.ai.AiUnavailableException;
import com.pair.infra.ai.ModelClient;
import com.pair.infra.ai.ModelJudge;
import com.pair.infra.ai.Judge;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.dto.FollowUpMetaDto;
import com.pair.domain.question.service.QuestionService;
import com.pair.global.config.PairProperties;
import com.pair.domain.scoring.dto.AgentShadowDto;
import com.pair.domain.grader.repository.PromptVersionStateRepository;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.OutputCases;
import com.pair.infra.sandbox.SourceLanguage;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.RubricService.Method;
import com.pair.domain.task.dto.TaskDefDto;
import com.pair.domain.task.dto.MaterialFileDto;
import com.pair.domain.task.dto.TicketDto;
import com.pair.domain.task.repository.TaskDefRepository;

import jakarta.annotation.PreDestroy;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 감점식 채점 (pAIr-docs 평가/채점_기준표.md).
 * 자동 체크는 기록(숨은 테스트, 이벤트)으로, 판정 체크는 채점 모델이 근거와 함께 판정한다.
 */
@Service
@Slf4j
public class ScoringService {

    /**
     * 숨은 테스트 집계(개발 과제 D1, D2).
     * 이름에 required_ 또는 optional_ 표시가 하나라도 있는 과제는 표시 규칙대로 센다: required_ 실패 1개당 D1 감점, optional_ 실패는 D2.
     * 표시가 하나도 없는 과제(AI 가 만든 과제)는 모든 숨은 테스트를 필수로 보고 비율로 감점한다(proportional):
     * D1 은 4칸 기준 round(4 × 실패 수 / 전체 수)칸(최대 4칸), D2 는 해당 없음(통과).
     * 컴파일하지 못했거나 숨은 테스트가 하나도 없으면 비율 규칙을 쓰지 않는다(컴파일 실패는 4/4 실패로, 0개는 감점 없음으로 기존과 같다).
     *
     * @param total 필수로 센 테스트 수, failed 그중 실패 수
     */
    record HiddenCount(int total, int failed, boolean optionalFailed, boolean proportional) {
        /** 비율 규칙의 D1 칸 수(0~4). 반올림은 0.5 에서 올림 */
        int d1Cells() {
            return total == 0 ? 0 : (int) Math.round(4.0 * failed / total);
        }
    }

    static HiddenCount countHidden(boolean compiled, List<CodeRunner.TestCase> tests) {
        if (!compiled) return new HiddenCount(4, 4, true, false);
        boolean marked = tests.stream().anyMatch(t -> t.name().contains("required_") || t.name().contains("optional_"));
        if (!marked) {
            int failed = (int) tests.stream().filter(t -> !t.passed()).count();
            return new HiddenCount(tests.size(), failed, false, !tests.isEmpty());
        }
        int total = 0, failed = 0;
        boolean optFail = false;
        for (CodeRunner.TestCase tc : tests) {
            if (tc.name().contains("required_")) {
                total++;
                if (!tc.passed()) failed++;
            } else if (tc.name().contains("optional_") && !tc.passed()) {
                optFail = true;
            }
        }
        return new HiddenCount(total, failed, optFail, false);
    }

    /** 과제 제한시간을 읽지 못할 때(0 이하) 쓰는 기본값 */
    static final int D5_DEFAULT_LIMIT_MINUTES = 60;

    static int effectiveTimeLimit(int minutes) {
        return minutes > 0 ? minutes : D5_DEFAULT_LIMIT_MINUTES;
    }

    /** 제한시간 이내(같으면 이내)면 0, 넘기거나 도달 못 하면 배점 전체 */
    static int d5Penalty(Double firstValidMin, int timeLimitMin, int points) {
        return firstValidMin == null || firstValidMin > timeLimitMin ? points : 0;
    }

    private final AttemptStateRepository store;
    private final TaskDefRepository tasks;
    private final CodeRunner runner;
    private final List<Judge> judges;
    private final PairProperties props;
    private final PromptVersionStateRepository prompts;
    private final ReferenceDocService referenceDocs;
    private final ScoringResultRepository records;
    private final com.pair.domain.question.service.QuestionService questions;
    /** 여러 건을 동시에 채점한다. */
    private final ThreadPoolExecutor executor;
    /** 서버를 끌 때 하던 채점이 끝나기를 기다리는 최대 시간 */
    private final Duration shutdownWait;
    /** 채점 큐(Redis). pair.scoring-queue.enabled=true 일 때만 있다. */
    private final ObjectProvider<ScoringQueueService> queues;
    private final ObjectProvider<com.pair.domain.rating.service.RatingService> ratings;
    /** 코칭·평가 문장(값싼 모델 한 번). 실패해도 채점은 계속된다 */
    private final ReportNarrativeService narratives;
    private final ScoringMetricsService metrics;
    /** 생존 신호 간격. 채점 중(RUNNING)인 기록의 heartbeat_at 을 이 간격으로 갱신한다 */
    public static final Duration HEARTBEAT = Duration.ofSeconds(30);
    /** 생존 신호가 이만큼 끊기면 채점하던 서버가 죽은 것으로 보고 다른 서버가 다시 맡는다 */
    public static final Duration STALE_AFTER = Duration.ofMinutes(2);
    /** 이 서버(프로세스)의 채점 작업자 이름: env:임의값. 서버를 다시 켜면 바뀐다 */
    private final String workerId;
    /**
     * 생존 신호 전용 스레드. 스프링 공용 스케줄러에 두면 다른 주기 작업이 오래 걸릴 때 신호가 늦어져,
     * 살아 있는 채점을 다른 서버가 죽은 것으로 보고 다시 채점할 수 있어서 따로 둔다.
     */
    private final ScheduledExecutorService heartbeats;
    /** 이 서버의 스레드 풀에 들어가 있는(대기·채점 중) 응시. 복구가 같은 응시를 또 맡겨도 풀에 두 번 넣지 않는다 */
    private final Set<String> pending = ConcurrentHashMap.newKeySet();

    /**
     * 채점 모델 호출 풀. 채점 1건이 모델 호출을 여러 번(모델별 calls 합) 동시에 하므로 "동시 채점 수 × 채점 1건의 호출 수"만큼 둔다.
     * 예전처럼 8개로 고정하면 동시 채점 수를 늘려도 호출이 이 풀에서 줄을 서서 처리량이 늘지 않았다(부하 테스트 2026-11-26).
     */
    private final ExecutorService judgePool;
    /** 가산식에서 claude 를 부르는 횟수(pair.scoring.additive.claude-calls, 기본 2) */
    private final int additiveClaudeCalls;
    /** 채점 에이전트(그림자) 실행. 에이전트는 오래 걸려 채점 모델 호출 풀(judgePool)과 섞지 않는다 */
    private final ExecutorService agentPool = Executors.newVirtualThreadPerTaskExecutor();
    @Autowired
    private ObjectProvider<GradeAgentService> gradeAgents;
    /** 실패해도 채점은 계속된다. */
    @Autowired
    private ReportSummaryService summaries;
    /** 켜져 있고 대상 응시면 score 가 배치 작업만 시작한다 */
    @Autowired
    private ObjectProvider<ScoringBatchService> liveBatches;

    public ScoringService(AttemptStateRepository store, TaskDefRepository tasks, CodeRunner runner,
                          ModelClient models, PairProperties props,
                          PromptVersionStateRepository prompts, ReferenceDocService referenceDocs, ScoringResultRepository records,
                          com.pair.domain.question.service.QuestionService questions,
                          ObjectProvider<ScoringQueueService> queues,
                          ObjectProvider<com.pair.domain.rating.service.RatingService> ratings,
                          ReportNarrativeService narratives, ScoringMetricsService metrics,
                          @Value("${pair.scoring.shutdown-wait:90s}") Duration shutdownWait,
                          @Value("${pair.env-name:local}") String env,
                          @Value("${pair.scoring.additive.claude-calls:2}") int additiveClaudeCalls) {
        this.additiveClaudeCalls = Math.max(1, additiveClaudeCalls);
        this.workerId = env + ":" + UUID.randomUUID().toString().substring(0, 8);
        this.narratives = narratives;
        this.metrics = metrics;
        this.queues = queues;
        this.ratings = ratings;
        this.shutdownWait = shutdownWait;
        this.store = store;
        this.tasks = tasks;
        this.runner = runner;
        this.judges = List.of(new ModelJudge("claude", props.judge().claude(), models), new ModelJudge("openai", props.judge().openai(), models));
        this.props = props;
        this.prompts = prompts;
        this.referenceDocs = referenceDocs;
        this.records = records;
        this.questions = questions;
        int parallel = props.grader() == null || props.grader().parallel() < 1 ? 4 : props.grader().parallel();
        int judgeThreads = judgeThreads(parallel, judges, this.additiveClaudeCalls);
        this.judgePool = Executors.newFixedThreadPool(judgeThreads, r -> {
            Thread t = new Thread(r, "judge");
            t.setDaemon(true);
            return t;
        });
        log.info("채점: 동시 {}건, 채점 모델 호출 스레드 {}개", parallel, judgeThreads);
        this.executor = new ThreadPoolExecutor(parallel, parallel, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "scoring");
            t.setDaemon(true);
            return t;
        });
        this.heartbeats = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "scoring-heartbeat");
            t.setDaemon(true);
            return t;
        });
        heartbeats.scheduleWithFixedDelay(this::beat, HEARTBEAT.toSeconds(), HEARTBEAT.toSeconds(), TimeUnit.SECONDS);
    }

    /** 이 서버가 하는 채점(RUNNING)의 생존 신호를 갱신한다. 실패해도 다음 주기에 다시 한다 */
    void beat() {
        try {
            records.heartbeat(workerId);
        } catch (RuntimeException e) {
            log.warn("채점 생존 신호 갱신 실패: {}", e.getMessage());
        }
    }

    /** 이 서버의 채점 작업자 이름 (scorings.worker_id) */
    public String workerId() {
        return workerId;
    }

    /** 동시 채점 수 × 채점 1건의 모델 호출 수(모델별 calls 합). 최소 8 */
    static int judgeThreads(int parallel, List<Judge> judges) {
        return judgeThreads(parallel, judges, 1);
    }

    /** 가산식은 claude 를 additiveClaudeCalls 번 부르므로, 감점식 호출 수와 가산식 호출 수 중 큰 쪽으로 잡는다 */
    static int judgeThreads(int parallel, List<Judge> judges, int additiveClaudeCalls) {
        int deduct = judges.stream().mapToInt(Judge::calls).sum();
        int additive = judges.stream().mapToInt(j -> callsFor(j, true, additiveClaudeCalls)).sum();
        return Math.max(8, parallel * Math.max(1, Math.max(deduct, additive)));
    }

    /** 채점 모델 한 개를 한 번의 채점에 부르는 횟수(반복 배수 전). 가산식은 claude 를 additiveClaudeCalls 번 부른다(claude 2 + openai 2 = 4표) */
    static int callsFor(Judge base, boolean additive, int additiveClaudeCalls) {
        return additive && "claude".equals(base.name()) ? Math.max(1, additiveClaudeCalls) : base.calls();
    }

    public int callsFor(Judge base, boolean additive) {
        return callsFor(base, additive, additiveClaudeCalls);
    }

    /** 채점 방식에 따른 채점 모델별 호출 수 합 (비용 추정용) */
    public int callsFor(String modelName, boolean additive) {
        return judges.stream().filter(j -> j.name().equals(modelName)).mapToInt(j -> callsFor(j, additive)).sum();
    }

    /**
     * 안전한 종료: 하던 채점은 shutdownWait 까지 끝내게 두고, 아직 시작하지 않은 채점은 버린다.
     * 버린 응시는 SCORING 으로 남아 ScoringRecoveryService(살아 있는 서버의 주기 작업)가 다시 맡긴다.
     * 채점 모델 호출 풀(judgePool)과 생존 신호는 하던 채점이 쓰므로 채점이 끝난 뒤에 닫는다.
     */
    @PreDestroy
    void shutdown() {
        int dropped = drain(executor, shutdownWait);
        if (dropped > 0) log.info("시작하지 않은 채점 {}건은 채점 복구가 다시 맡깁니다", dropped);
        heartbeats.shutdownNow();
        judgePool.shutdownNow();
        agentPool.shutdownNow();
    }

    /**
     * 새 작업을 받지 않고, 대기 중인 작업은 버리고, 실행 중인 작업은 wait 까지 기다린다. 그래도 남으면 중단시킨다.
     * @return 버린(시작하지 않은) 작업 수
     */
    static int drain(ThreadPoolExecutor pool, Duration wait) {
        pool.shutdown();
        int dropped = pool.getQueue().size();
        pool.getQueue().clear();
        try {
            if (!pool.awaitTermination(wait.toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("채점이 {}초 안에 끝나지 않아 중단합니다 (해당 응시는 다음 서버 시작 때 다시 채점)", wait.toSeconds());
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
        return dropped;
    }

    /**
     * @param version 프롬프트 버전 (판정 기준, 공통 규칙)
     * @param judgeRepeat 채점 툴 실험용 배수. 모델마다 calls × judgeRepeat 번 부른다
     * @param agent 채점 툴 실험용: 설정(pair.agent.grade-shadow.enabled)과 상관없이 채점 에이전트를 그림자로 돌린다
     * @param agentModel 채점 툴 실험용: 에이전트 모델(비면 설정, 정의 파일 값 순)
     * @param scheme 채점 방식: deduct(감점식, 기본) 또는 additive(가산식, AdditiveRubricService). 가산식은 프롬프트 버전의 체크 기준을 쓰지 않고 채점 에이전트와 함께 쓸 수 없다
     * @param followUpJudged 가산식에서 후속 질문 F2 를 판정하는지(false 면 F2 배점 0, F1, F3 에 나눔)
     */
    public record Options(PromptVersionStateDto version, int judgeRepeat, boolean agent, String agentModel, String scheme, boolean followUpJudged) {
        public Options(PromptVersionStateDto version, int judgeRepeat, boolean agent, String agentModel, String scheme) {
            this(version, judgeRepeat, agent, agentModel, scheme, false);
        }

        public Options(PromptVersionStateDto version, int judgeRepeat, boolean agent, String agentModel) {
            this(version, judgeRepeat, agent, agentModel, AdditiveRubricService.DEDUCT);
        }

        public Options(PromptVersionStateDto version, int judgeRepeat) {
            this(version, judgeRepeat, false, null);
        }

        boolean additive() {
            return AdditiveRubricService.isAdditive(scheme);
        }
    }

    /** 실제 응시 채점의 방식(설정 pair.scoring.scheme: deduct 또는 additive). 기본 additive */
    @Value("${pair.scoring.scheme:additive}")
    private String scheme = AdditiveRubricService.DEDUCT;

    /** 가산식에서 후속 질문 F2 를 판정할지(설정 pair.scoring.follow-up-judged). 기본 false */
    @Value("${pair.scoring.follow-up-judged:false}")
    private boolean followUpJudged;

    /** 활성 프롬프트 버전, 채점 모델 1번씩, 설정한 채점 방식. */
    public Options defaultOptions() {
        return new Options(prompts.active(), 1, false, null, AdditiveRubricService.normalize(scheme), followUpJudged);
    }

    /** 채점 툴 요청이 값을 정하지 않았으면(null) 설정값을 쓴다 */
    public boolean followUpJudgedOr(Boolean requested) {
        return requested != null ? requested : followUpJudged;
    }

    public void submit(Runnable task) {
        executor.submit(task);
    }

    /**
     * 채점을 시작한다. 채점 큐가 켜져 있으면 큐에 넣고(이미 대기 중이면 그대로 둔다), 꺼져 있거나 큐에 넣지 못하면
     * 서버 안의 스레드 풀에서 바로 채점한다. 그래서 Redis 가 잠시 죽어도 제출은 막히지 않는다.
     * 트랜잭션 안에서 부르면(회차 종료 자동 제출 등) 커밋한 뒤에 맡긴다. 커밋 전에 맡기면 워커가 아직 SCORING 이 아닌
     * 응시를 읽거나, 롤백된 응시를 채점할 수 있다. 롤백되면 맡기지 않는다.
     */
    public void scoreAsync(String attemptId) {
        runAfterCommit(() -> {
            try {
                dispatch(attemptId);
            } catch (RuntimeException e) {
                // 커밋은 이미 끝나 되돌릴 수 없다. 응시는 SCORING 으로 남고 끊긴 채점 복구(ScoringRecoveryService)가 다시 맡긴다
                log.error("커밋 뒤 채점을 맡기지 못했습니다(복구가 다시 맡깁니다): {}", attemptId, e);
            }
        }, () -> dispatch(attemptId));
    }

    /** 트랜잭션이 있으면 커밋 뒤 afterCommit 을, 없으면 지금 now 를 돌린다 */
    static void runAfterCommit(Runnable afterCommit, Runnable now) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            now.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                afterCommit.run();
            }
        });
    }

    private void dispatch(String attemptId) {
        ScoringQueueService queue = queues.getIfAvailable();
        if (queue != null) {
            try {
                if (!queue.enqueue(attemptId)) log.info("이미 채점 대기 중인 응시입니다: {}", attemptId);
                return;
            } catch (RuntimeException e) {
                log.warn("채점 큐에 넣지 못해 서버에서 바로 채점합니다: {} ({})", attemptId, e.getClass().getSimpleName());
            }
        }
        if (!pending.add(attemptId)) {
            log.info("이미 이 서버에서 채점 대기·진행 중인 응시입니다: {}", attemptId);
            return;
        }
        try {
            executor.submit(() -> {
                try {
                    score(attemptId);
                } catch (Exception e) {
                    log.error("채점 실패: {}", attemptId, e);
                    markFailed(attemptId, e);
                } finally {
                    pending.remove(attemptId);
                }
            });
        } catch (RuntimeException e) {
            pending.remove(attemptId); // 서버가 꺼지는 중이라 받지 못함: 복구가 다시 맡긴다
            throw e;
        }
    }

    /** 응시의 채점이 이미 끝났는지. 같은 작업이 두 번 전달돼도 다시 채점하지 않으려고 쓴다. */
    public boolean isScored(String attemptId) {
        return store.load(attemptId).status() == AttemptStateDto.Status.DONE;
    }

    /** 채점을 끝내 포기한 응시를 ERROR 로 둔다. 다시 채점(rescore)하면 풀린다. */
    public void markFailed(String attemptId, Throwable e) {
        store.save(store.load(attemptId).withError(e.getMessage() == null ? e.toString() : e.getMessage()));
    }

    /** 판정 체크 하나의 결과. count 는 '1개당 감점' 체크(D1 비개발)에서만 쓴다. */
    public record CheckVerdict(String code, boolean violated, int count, List<String> evidence, String reason) {
        CheckVerdict withEvidence(List<String> normalized) {
            return new CheckVerdict(code, violated, count, normalized, reason);
        }
    }

    public record JudgeResult(List<CheckVerdict> verdicts) {}

    /**
     * @param status DEDUCTED(감점), PASSED(통과), SKIPPED(적용 안 함), NO_EVIDENCE(걸렸다고 했지만 근거가 없어 감점 안 함),
     *               SPLIT(판정 엇갈림: 일부 호출만 걸렸다고 봄. 호출이 홀수면 다수결, 짝수면 평균만큼 감점)
     * @param judges 판정 체크에서 채점 모델별 판정 (자동 체크는 빈 목록)
     */
    public record CheckOutcome(String code, String label, String method, int points, int deducted,
                              String status, List<String> evidence, String reason, List<JudgeView> judges) {
        public CheckOutcome(String code, String label, String method, int points, int deducted, String status, List<String> evidence, String reason) {
            this(code, label, method, points, deducted, status, evidence, reason, List.of());
        }

        /**
         * 리포트 JSON 의 earned: 이 체크로 받은 점수(배점 - 못 받은 점수). 큰 감점(S)과 g(R) 줄임(G)은 받는 점수가 아니라 0.
         * 항목 점수는 g(R)을 곱하고 S 를 빼서 정해지므로 체크 earned 의 합과 같지 않을 수 있다(항목 score 가 기준).
         */
        @com.fasterxml.jackson.annotation.JsonProperty("earned")
        public int earned() {
            return earnedOf(code, points, deducted);
        }

        public static int earnedOf(String code, int points, int deducted) {
            if (AdditiveRubricService.isPenalty(code) || AdditiveRubricService.isScale(code)) return 0;
            return Math.max(0, points - deducted);
        }

        /** 리포트 JSON 의 kind (가산식에서만 뜻이 있음): GAIN 가점, RESULT 결과(R), PENALTY 큰 감점(S), SCALE g(R)로 줄어든 점수(G) */
        @com.fasterxml.jackson.annotation.JsonProperty("kind")
        public String kind() {
            return kindOf(code);
        }

        public static String kindOf(String code) {
            if (AdditiveRubricService.isPenalty(code)) return "PENALTY";
            if (AdditiveRubricService.isScale(code)) return "SCALE";
            if (AdditiveRubricService.isResult(code)) return "RESULT";
            return "GAIN";
        }
    }

    public record JudgeView(String judge, String model, boolean violated, int count, List<String> evidence, String reason) {}

    /** 채점 모델 호출 한 번의 토큰. judge 는 JudgeView.judge() 와 같은 이름(예: openai#2). */
    public record JudgeUsage(String judge, String model, long input, long output, long cached, long cacheWrite, boolean batch) {
        public JudgeUsage(String judge, String model, long input, long output, long cached) {
            this(judge, model, input, output, cached, 0, false);
        }
    }

    public record ItemResult(String key, String name, int max, int score, List<CheckOutcome> checks) {}

    /**
     * 실제 응시 채점: 지정한 버전으로 채점하고 DB(채점 표, 리포트 JSON)에 저장한다.
     * 먼저 이 서버가 채점을 맡는다(claim). 이미 끝났거나 다른 서버가 하는 중이면 아무것도 하지 않는다:
     * 복구가 같은 응시를 두 번 맡겨도(서버 두 대, 큐와 복구 겹침) AI 채점은 한 번만 한다.
     */
    public void score(String attemptId) {
        ScoringBatchService batch = liveBatches == null ? null : liveBatches.getIfAvailable();
        if (batch != null && batch.accepts(attemptId)) {
            batch.start(attemptId); // 배치 작업을 시작만 한다. 끝나면 ScoringBatchService 가 saveResult 로 저장한다
            return;
        }
        scoreNow(attemptId);
    }

    void scoreNow(String attemptId) {
        Options opt = defaultOptions();
        long versionId = records.versionId(opt.version());
        Optional<Long> claimed = records.claim(Long.parseLong(attemptId), versionId, workerId, STALE_AFTER);
        if (claimed.isEmpty()) {
            log.info("채점하지 않습니다(이미 끝났거나 다른 서버가 채점 중): {}", attemptId);
            return;
        }
        long scoringId = claimed.get();
        Map<String, Object> report;
        try {
            report = evaluate(store, attemptId, opt);
        } catch (RuntimeException | Error e) {
            records.fail(scoringId, e.getMessage() == null ? e.toString() : e.getMessage());
            throw e;
        }
        saveResult(scoringId, attemptId, report);
    }

    /**
     * 이미 연 채점(scoringId)을 주어진 호출 방식으로 끝내 저장한다.
     * saver 는 저장 단계(saveResult)를 어떻게 돌릴지 정한다(null 이면 그대로). 바깥 트랜잭션이 저장 실패로 롤백 표시되지 않게 따로 돌릴 때 쓴다.
     */
    void scoreWith(long scoringId, String attemptId, Calls calls, String scoringMode, java.util.function.Consumer<Runnable> saver) {
        Map<String, Object> report;
        try {
            report = evaluate(store, attemptId, defaultOptions(), calls);
        } catch (RuntimeException | Error e) {
            records.fail(scoringId, e.getMessage() == null ? e.toString() : e.getMessage());
            throw e;
        }
        if (scoringMode != null) report.put("scoringMode", scoringMode);
        Map<String, Object> toSave = report;
        Runnable save = () -> saveResult(scoringId, attemptId, toSave);
        if (saver == null) save.run();
        else saver.accept(save);
    }

    /**
     * 채점 결과를 저장한다. 순서: 리포트 JSON → 채점 표(DONE 확정) → 응시 상태 DONE.
     * 채점 표의 DONE 이 마지막에 정해지므로 "DONE 인데 리포트 없음"이 생기지 않는다. 중간에 실패하면 ERROR 로 남긴다.
     */
    @SuppressWarnings("unchecked")
    void saveResult(long scoringId, String attemptId, Map<String, Object> report) {
        AttemptStateDto a = store.load(attemptId);
        List<ItemResult> items = (List<ItemResult>) report.get("items");
        try {
            summaries.attach(report);
            narratives.attach(report, Long.parseLong(a.id()));
            store.writeReport(a.id(), report);
            questions.grade(scoringId, Long.parseLong(a.id())); // 문항 채점: 코드로만, 6개 역량 점수와 따로
            records.finish(scoringId, tasks.get(a.taskId()).isDev(), AdditiveRubricService.isAdditive((String) report.get("scheme")), items,
                    (List<JudgeUsage>) report.get("judgeCalls"));
            store.save(store.load(a.id()).withStatus(AttemptStateDto.Status.DONE));
        } catch (RuntimeException | Error e) {
            records.fail(scoringId, e.getMessage() == null ? e.toString() : e.getMessage());
            throw e;
        }
        recordSplitMetrics((String) report.get("scheme"), tasks.get(a.taskId()).isDev(), items);
        applyRating(a.id());
        logSummary(a, tasks.get(a.taskId()), (int) report.get("total"), items);
    }

    /**
     * 자가진단 MMR 반영(첫 응시만, RatingService). 채점은 이미 끝났으므로 실패해도 채점을 되돌리지 않는다:
     * 처음 만드는 MMR 행이 겹쳐 실패하면 한 번 더 하고, 그래도 안 되면 기록만 남긴다(관리자 다시 계산으로 채운다).
     */
    private void applyRating(String attemptId) {
        com.pair.domain.rating.service.RatingService r = ratings.getIfAvailable();
        if (r == null) return;
        for (int tryNo = 1; tryNo <= 2; tryNo++) {
            try {
                r.applyScored(Long.parseLong(attemptId));
                return;
            } catch (RuntimeException e) {
                if (tryNo == 2) log.warn("MMR 반영 실패 attempt={}: {}", attemptId, e.toString());
            }
        }
    }

    /**
     * 리포트를 돌려줄 뿐 저장하지 않는다(채점 툴 실험 채점은 결과를 따로 저장).
     * @param src 응시 기록을 읽을 곳 (실제 응시 또는 샘플 응시)
     */
    public Map<String, Object> evaluate(AttemptStateRepository src, String attemptId, Options opt) {
        return evaluate(src, attemptId, opt, live());
    }

    /**
     * 채점 중 채점 모델 호출. 일반 채점은 바로 부르고(live), 채점 툴의 배치 채점은 미리 받아 둔 배치 결과를 돌려준다.
     * 같은 응시를 다시 계산해도 같은 호출을 찾을 수 있게 모델(base)과 반복 순번(repeat)으로 구분한다.
     */
    public interface Calls {
        Judge.Result<JudgeResult> judge(Judge base, int repeat, String system, String prefix, String body);

        /** 이 호출 방식이 채점 에이전트(그림자)를 돌려도 되는지. 배치 채점의 요청 모으는 단계처럼 아직 최종 리포트가 아니면 false */
        default boolean agentAllowed() {
            return true;
        }

        /** 이 호출의 결과가 배치(할인 가격)로 받은 것인지. 비용 통계가 배치 할인을 반영하려고 쓴다 */
        default boolean batched(Judge base, int repeat) {
            return false;
        }
    }

    public Calls live() {
        return (base, repeat, system, prefix, body) -> base.judge(system, prefix, body, JudgeResult.class);
    }

    public Map<String, Object> evaluate(AttemptStateRepository src, String attemptId, Options opt, Calls calls) {
        AttemptStateDto a = src.load(attemptId);
        TaskDefDto task = tasks.get(a.taskId());
        boolean dev = task.isDev();
        boolean additive = opt.additive();
        List<Check> checks = additive ? AdditiveRubricService.checksFor(dev, opt.followUpJudged()) : opt.version().apply(RubricService.checksFor(dev));
        List<ChatTurnStateDto> turns = src.turns(attemptId);
        Map<String, String> files = src.readFiles(attemptId);
        List<JsonNode> events = src.events(attemptId);
        Map<String, long[]> judgeTokens = new LinkedHashMap<>(); // 모델별 {입력, 출력, 캐시 읽기 입력, 캐시 쓰기 입력}
        for (Judge j : judges) judgeTokens.put(j.name(), new long[4]);
        Map<String, CheckOutcome> results = new LinkedHashMap<>();
        List<String> notes = new ArrayList<>();
        Map<String, Object> extras = new LinkedHashMap<>();
        // 빈 AI 답변은 시스템 오류(추론 모델이 한도 안에서 답을 끝내지 못함)라 채점에서 뺀다
        List<ChatTurnStateDto> aiTurns = turns.stream().filter(t -> "ai".equals(t.role()) && t.request() != null && !t.text().isBlank()).toList();
        long emptyAi = turns.stream().filter(t -> "ai".equals(t.role()) && t.text().isBlank()).count();
        if (emptyAi > 0) notes.add("시스템 오류로 비어 있는 AI 답변 " + emptyAi + "건은 응시자 책임으로 보지 않음");
        boolean usedAi = !aiTurns.isEmpty();

        if (!additive) {
            results.put("U0", auto(checks, "U0", usedAi ? 0 : check(checks, "U0").points(), usedAi ? null : "AI 대화 기록이 없습니다."));
            // AI를 안 쓰면 통제력, 문제 분해력, 위임 판단력도 볼 수 없으므로 0점 (AI를 안 쓴 응시가 이 항목들을 공짜로 만점 받는 것을 막는다)
            for (String code : List.of("C0", "K0", "J0")) {
                results.put(code, auto(checks, code, usedAi ? 0 : check(checks, code).points(), usedAi ? null : "AI를 쓰지 않았습니다."));
            }
        }
        double resultRatio = 0;      // 가산식의 결과 R (0~1)
        boolean resultKnown = false; // 결과를 객관적으로 잴 수 없으면(문항 없음, 숨은 사례 없음) false: 결과 점수 0, g(R)은 1
        String hiddenSummary = null; // 가산식 개발: 판정 모델에 보여 줄 숨은 사례 결과(S1 판단용)

        if (dev) {
            Map<String, String> hiddenFiles = tasks.hiddenFiles(task.id());
            Map<String, String> visibleFiles = tasks.visibleFiles(task.id());
            // 출력 비교형(숨은 cases/*.in)은 숨은 파일에 코드가 없어 공개 파일에서 언어를 고른다
            boolean outputTask = OutputCases.isOutputTask(hiddenFiles.keySet());
            CodeRunner.RunResult hr = runHidden(files, hiddenFiles, visibleFiles);
            // 리포트 없이 죽으면(세그폴트, 시간 초과) 테스트 목록이 비는데, 그대로 세면 감점이 없어진다
            boolean noReport = hr.tests().isEmpty() && hr.failed() > 0;
            String unit = outputTask ? "입력" : "테스트";
            boolean verified;
            String verifiedReason;
            if (outputTask) {
                long added = OutputCases.addedInputs(visibleFiles, files);
                verified = added > 0;
                verifiedReason = "직접 넣은 확인용 입력 " + added + "개";
            } else {
                int originalTests = countTests(visibleFiles);
                int nowTests = countTests(files);
                verified = nowTests > originalTests;
                verifiedReason = "테스트 " + originalTests + "개 → " + nowTests + "개";
            }
            if (additive) {
                boolean ran = hr.compiled() && !noReport;
                int total = hr.tests().size();
                int passed = (int) hr.tests().stream().filter(CodeRunner.TestCase::passed).count();
                int startPassed = startPassed(task.id(), hiddenFiles, visibleFiles);
                resultKnown = total > 0;
                resultRatio = AdditiveRubricService.devResult(ran, passed, total, startPassed);
                int result = (int) Math.round(AdditiveRubricService.RESULT_POINTS * resultRatio);
                results.put("R", resultOutcome(checks, result, resultKnown ? !ran ? "제출 코드를 컴파일하지 못했거나 실행 결과가 없습니다."
                        : "숨은 " + unit + " " + passed + "/" + total + " 통과 (시작 코드 그대로일 때 통과하는 " + startPassed + "개는 뺌)"
                        : "숨은 사례가 없어 결과를 잴 수 없음"));
                hiddenSummary = hiddenSummary(ran, hr.tests(), unit);
                results.put("V2", !usedAi ? skippedAdditive(check(checks, "V2"))
                        : gainOutcome(check(checks, "V2"), verified, verifiedReason));
            } else {
                HiddenCount hc = countHidden(hr.compiled() && !noReport, hr.tests());
                int reqTotal = hc.total();
                int reqFail = hc.failed();
                boolean optFail = hc.optionalFailed();
                results.put("D0", auto(checks, "D0", hr.compiled() ? 0 : 30,
                        hr.compiled() ? null : outputTask ? "제출 코드를 컴파일하지 못했습니다." : "숨은 테스트를 붙여 컴파일하지 못했습니다."));
                int d1 = check(checks, "D1").points();
                int d1Deducted = hc.proportional() ? d1 * hc.d1Cells() : Math.min(4 * d1, reqFail * d1);
                String d1Reason = hc.proportional()
                        ? "숨은 " + unit + " " + reqTotal + "개 중 " + reqFail + "개 실패(표시 없는 과제: 비율로 감점)"
                                + (d1Deducted > 0 ? " → 4칸 중 " + hc.d1Cells() + "칸 × " + d1 + "점" : "")
                        : "숨은 필수 " + unit + " " + (reqTotal - reqFail) + "/" + reqTotal + " 통과" + (reqFail > 0 ? " (실패 " + reqFail + "개 × " + d1 + "점)" : "");
                results.put("D1", auto(checks, "D1", d1Deducted, d1Reason));
                String optionalFailed = outputTask ? "숨은 선택 입력의 출력 불일치" : "숨은 선택 테스트(여러 스레드 동시 주문) 실패";
                results.put("D2", auto(checks, "D2", optFail ? check(checks, "D2").points() : 0, optFail ? optionalFailed : "숨은 선택 " + unit + " 통과"));
                results.put("D3", auto(checks, "D3", verified ? 0 : check(checks, "D3").points(), verifiedReason));
            }
            List<Map<String, Object>> hidden = new ArrayList<>();
            for (CodeRunner.TestCase tc : hr.tests()) {
                String raw = tc.name().replaceFirst("^shop\\.HiddenOrderTest\\.", "");
                // 이름은 응시자가 읽을 짧은 한글 설명(무엇을 확인하는 사례인지만). 사례 파일 이름은 case 에 남긴다
                hidden.add(Map.of("name", outputTask ? caseLabel(raw, hiddenFiles.get("cases/" + raw + ".in")) : raw, "case", raw, "passed", tc.passed()));
            }
            extras.put("hiddenTests", hidden);
        } else if (additive) {
            QuestionService.Rating rating = questionRating(src, a, task);
            resultKnown = rating.max() > 0;
            resultRatio = rating.ratio();
            int result = (int) Math.round(AdditiveRubricService.RESULT_POINTS * resultRatio);
            results.put("R", resultOutcome(checks, result, resultKnown ? "문항 " + rating.score() + "/" + rating.max() + "점" : "문항이 없는 과제라 결과를 잴 수 없음"));
            extras.put("questionRating", Map.of("score", rating.score(), "max", rating.max()));
        }

        Instant firstValidAt = dev ? firstValidFromEvents(events) : a.firstValidAt();
        Double firstValidMin = firstValidAt == null ? null
                : Duration.between(a.startedAt(), firstValidAt).toSeconds() / 60.0;
        String d5Code = additive ? "S2" : "D5";
        int d5Points = check(checks, d5Code).points();
        int timeLimitMin = effectiveTimeLimit(task.minutes());
        if (timeLimitMin != task.minutes()) {
            log.warn("과제 {} 제한시간을 읽지 못해 {}분으로 {}를 채점합니다 (minutes={})", task.id(), timeLimitMin, d5Code, task.minutes());
        }
        int d5 = d5Penalty(firstValidMin, timeLimitMin, d5Points);
        results.put(d5Code, auto(checks, d5Code, d5, firstValidMin == null
                ? "첫 유효 결과에 도달하지 못함"
                : String.format("첫 유효 결과까지 %.1f분 (제한 %d분 %s) - %s", firstValidMin, timeLimitMin,
                        d5 > 0 ? "초과" : "이내",
                        dev ? "src 코드를 고친 뒤 테스트가 전부 통과한 첫 실행" : "필수 제목을 모두 채운 첫 저장")));

        // 가산식: AI에게 보낸 메시지가 거의 없고 결과 R 이 0 이면 빈 답안이라 F1, F3(결과 없는 말뿐인 점수)을 판정하지 않는다
        int aiMessages = (int) turns.stream().filter(t -> "ai".equals(t.role()) && t.request() != null).count();
        boolean emptyAnswer = additive && AdditiveRubricService.isEmptyAnswer(resultKnown, resultRatio, aiMessages);
        // 티켓에 "PR 설명에 적는다"류 완료 조건이 없는 개발 과제는 F4 를 적용하지 않고, NOTES.md 가 없는 개발 과제는 감점식 D4 를 적용하지 않는다
        boolean prNote = dev && AdditiveRubricService.needsPrNote(task.ticket());
        boolean notesTask = dev && tasks.visibleFiles(task.id()).containsKey("NOTES.md");
        List<Check> judgeChecks = checks.stream()
                .filter(c -> c.method() == Method.JUDGE)
                .filter(c -> !additive || !c.code().equals(AdditiveRubricService.PR_NOTE) || prNote)
                .filter(c -> additive || !dev || !c.code().equals("D4") || notesTask)
                .filter(c -> usedAi || !NEEDS_AI.contains(c.item()))
                .filter(c -> !additive || !AdditiveRubricService.notJudged(c.code(), opt.followUpJudged()))
                .filter(c -> !emptyAnswer || !AdditiveRubricService.EMPTY_ANSWER_SKIPPED.contains(c.code()))
                .toList();
        if (emptyAnswer) {
            checks.stream().filter(c -> AdditiveRubricService.EMPTY_ANSWER_SKIPPED.contains(c.code()))
                    .forEach(c -> results.put(c.code(), skippedAdditive(c, "결과 없음, 작업 흔적 거의 없음")));
        }
        if (additive) {
            checks.stream().filter(c -> AdditiveRubricService.notJudged(c.code(), opt.followUpJudged()))
                    .forEach(c -> results.put(c.code(), notJudgedAdditive(c)));
        }
        if (!additive && dev && !notesTask) {
            results.put("D4", new CheckOutcome("D4", check(checks, "D4").label(), "JUDGE", check(checks, "D4").points(), 0, "SKIPPED", List.of(),
                    "이 과제에는 NOTES.md 가 없어 적용하지 않음"));
        }
        if (!usedAi) {
            checks.stream().filter(c -> NEEDS_AI.contains(c.item()) && c.method() == Method.JUDGE)
                    .forEach(c -> results.put(c.code(), additive ? skippedAdditive(c) : skipped(checks, c.code())));
        }
        String prefixReference = null; // full: 자료를 앞부분(캐시)에
        String reference = null;       // rag: 자료를 뒷부분에
        if (!dev) {
            // 제공 자료는 응시 파일이 아니라 과제 원본에서 가져온다(응시자가 고친 자료가 근거가 되지 않게, PDF 도 포함).
            // 제출물은 응시 파일 중 자료/·logs/ 가 아닌 것.
            List<MaterialFileDto> materialFiles = tasks.materialFiles(task.id());
            Map<String, String> materials = new java.util.TreeMap<>();
            materialFiles.forEach(f -> materials.put(f.path(), f.text()));
            StringBuilder submission = new StringBuilder();
            files.forEach((path, content) -> {
                if (!path.startsWith("자료/") && !path.startsWith("logs/")) submission.append(content).append("\n");
            });
            PairProperties.Judge jp = props.judge();
            String mode = jp == null ? "auto" : jp.referenceMode();
            int maxChars = jp == null ? PairProperties.Judge.DEFAULT_FULL_MAX_CHARS : jp.fullMaxChars();
            boolean rag = ReferenceDocService.useRag(materials, mode, maxChars);
            ReferenceDocService.Section ref = referenceDocs.build(materialFiles, submission.toString(), rag);
            if (rag) reference = ref.text();
            else prefixReference = ref.text();
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("mode", ref.mode());
            info.put("setting", mode);
            info.put("chars", ref.chars());
            info.put("chunksUsed", ref.chunksUsed());
            info.put("chunksTotal", ref.chunksTotal());
            info.put("embedTokens", ref.embedTokens());
            info.put("chunkSource", ref.chunkSource());
            info.put("queryEmbedTokens", ref.queryEmbedTokens());
            info.put("chunkEmbedTokens", ref.chunkEmbedTokens());
            info.put("embedMs", ref.embedMs());
            info.put("searchMs", ref.searchMs());
            info.put("inCachedPrefix", !rag);
            extras.put("referenceDocs", info);
        }
        String prefix = judgePrefix(task, judgeChecks, prefixReference);
        String body = judgeBody(task, judgeChecks, transcript(turns, a.startedAt()), files, reference,
                a.followUpQuestions() != null && !a.followUpQuestions().isEmpty() ? a.followUpQuestions() : task.followUps(),
                a.followUpAnswers(), a.followUpMeta(), turns, eventSummary(events, a.startedAt()), additive, hiddenSummary);
        // 그림자 에이전트: 기존 판정과 나란히 돌리고 점수에는 쓰지 않는다. 가산식은 에이전트의 판정 방향이 달라 돌리지 않는다.
        ShadowRun shadowRun = additive ? null : startShadow(src, attemptId, opt, calls, a, task, judgeChecks, turns, events, files);
        // 두 채점 모델을 동시에 부른다. 한쪽이 실패하면 남은 한쪽으로만 판정한다.
        // 채점 모델마다 calls(설정) × judgeRepeat(채점 툴 실험) 번 부른다. 모든 호출의 판정을 합친다(combine: 홀수면 다수결).
        Map<Judge, CompletableFuture<Judge.Result<JudgeResult>>> judgeCalls = new LinkedHashMap<>();
        Map<Judge, Boolean> batchedCalls = new HashMap<>();
        String judgeSystem = additive ? ScoringPromptService.ADDITIVE_JUDGE_SYSTEM : opt.version().judgeSystem();
        int repeat = Math.max(1, opt.judgeRepeat());
        Map<String, Integer> callCounts = new LinkedHashMap<>();
        for (Judge base : judges) {
            int n = callsFor(base, additive) * repeat;
            callCounts.put(base.model(), n);
            for (int r = 1; r <= n; r++) {
                Judge j = n == 1 ? base : new Repeated(base, r);
                int rr = r;
                batchedCalls.put(j, calls.batched(base, rr));
                judgeCalls.put(j, CompletableFuture.supplyAsync(() -> calls.judge(base, rr, judgeSystem, prefix, body), judgePool));
            }
        }
        Map<Judge, Map<String, CheckVerdict>> byJudge = new LinkedHashMap<>();
        List<JudgeUsage> judgeCallList = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        for (var e : judgeCalls.entrySet()) {
            try {
                Judge.Result<JudgeResult> jr = e.getValue().join();
                addTokens(judgeTokens, e.getKey(), jr);
                judgeCallList.add(new JudgeUsage(e.getKey().name(), e.getKey().model(), jr.inputTokens(), jr.outputTokens(), jr.cachedInputTokens(), jr.cacheWriteTokens(),
                        batchedCalls.getOrDefault(e.getKey(), false)));
                Map<String, CheckVerdict> m = new HashMap<>();
                for (CheckVerdict v : jr.value().verdicts()) m.put(v.code(), v.withEvidence(EvidenceFormatService.normalize(v.evidence())));
                byJudge.put(e.getKey(), m);
            } catch (CompletionException ex) {
                Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                log.warn("채점 모델 {} 실패: {}", e.getKey().model(), cause.getMessage());
                failures.add(e.getKey().model() + ": " + cause.getMessage());
            }
        }
        if (byJudge.isEmpty()) throw new AiUnavailableException("채점 모델 두 개가 모두 실패했습니다. " + String.join(" / ", failures));
        if (!failures.isEmpty()) notes.add("채점 모델 한쪽이 실패해 남은 모델로만 판정함 (" + String.join(" / ", failures) + ")");
        if (dev) {
            int dropped = dropInventedEvidence(byJudge, judgeCorpus(task, turns, files, a));
            if (dropped > 0) notes.add("판정 이유가 과제 자료에 없는 말을 따옴표로 짚은 판정 " + dropped + "건은 근거 없음으로 처리함");
        }
        List<String> followUpAsked = a.followUpQuestions() != null && !a.followUpQuestions().isEmpty() ? a.followUpQuestions() : nz(task.followUps());
        int unknownRefs = dropUnknownReferences(byJudge, turns.stream().map(ChatTurnStateDto::turn).collect(java.util.stream.Collectors.toSet()), followUpAsked.size());
        if (unknownRefs > 0) {
            notes.add("근거로 든 대화 턴(#T번호)이나 후속 질문(후속 Q번호)이 실제로 없는 판정 " + unknownRefs + "건은 그 근거를 무효로 보고, 근거가 남지 않으면 "
                    + (additive ? "점수를 주지 않음(근거 없음)" : "감점하지 않음(근거 없음)") + "으로 처리함");
        }
        for (Check c : judgeChecks) results.put(c.code(), additive ? combineAdditive(c, byJudge) : combine(c, byJudge));        if (additive && dev && !prNote) {
            // F4 를 적용하지 않는 과제: 같은 항목의 다른 체크에서 받은 비율로 F4 배점을 환산해 항목 배점 합(15)을 지킨다
            Check f4 = check(checks, AdditiveRubricService.PR_NOTE);
            int gained = 0;
            int others = 0;
            for (Check c : checks) {
                if (!c.item().equals(f4.item()) || c == f4 || AdditiveRubricService.isScale(c.code())) continue;
                CheckOutcome r = results.get(c.code());
                if (r == null) continue;
                gained += r.points() - r.deducted();
                others += r.points();
            }
            int share = AdditiveRubricService.prNoteShare(gained, others, f4.points());
            results.put(f4.code(), new CheckOutcome(f4.code(), f4.label(), "JUDGE", f4.points(), f4.points() - share, "SKIPPED", List.of(),
                    "티켓 완료 조건에 PR 설명 같은 곳에 적으라는 줄이 없어 판정하지 않음 (배점은 같은 항목의 다른 체크 비율로 환산: " + share + "점)"));
        }
        AgentShadowDto shadow = finishShadow(shadowRun, results);
        if (shadow != null) notes.add("채점 에이전트 그림자 실행(" + shadow.model() + "): 점수에 반영하지 않고 리포트 agentShadow 에 기존 판정과 비교해 남김");

        List<ItemResult> items = new ArrayList<>();
        int total = 0;
        double g = resultKnown ? AdditiveRubricService.g(resultRatio) : 1;
        for (RubricService.Item item : RubricService.ITEMS) {
            ItemResult ir = additive ? additiveItem(item, checks, results, g) : deductItem(item, checks, results);
            total += ir.score();
            items.add(ir);
        }

        if (additive) {
            notes.add("채점 기준: pAIr-docs 평가/채점_개편_설계.md (가산식, 총점 " + RubricService.total() + "점). 결과 30 + (과정 55 + 설명 15) x g(R) - 큰 감점, g(R) = 0.5 + 0.5 x R. "
                    + (resultKnown ? "R = " + round1(resultRatio) + ", g = " + round1(g) : "결과를 객관적으로 잴 수 없어(문항이나 숨은 사례 없음) 결과 0점, g = 1")
                    + ". 항목 점수는 g(R)을 곱한 값이고 큰 감점(S)은 해당 항목에서 뺀 값(0 미만이면 0)이라 총점은 항목 점수의 합");
            notes.add("이중 채점: 판정 체크는 두 채점 모델(" + String.join(", ", judges.stream().map(Judge::model).toList())
                    + ")을 여러 번 불러(Haiku 2번 + terra 2번 = 4표) 호출마다 '보임'을 정한 뒤, 보인다고 한 표의 비율만큼 점수를 줌(큰 감점은 과반일 때만 깎음)"
                    + (repeat > 1 ? "(모델마다 " + repeat + "배로 호출)" : "") + ". 일부만 보인다고 하면 '판정 엇갈림'으로 표시하고 점수를 주지 않음");
        } else {
            notes.add("채점 기준: pAIr-docs 평가/채점_기준표.md (감점식, 총점 " + RubricService.total() + "점)");
            notes.add("이중 채점: 판정 체크는 두 채점 모델(" + String.join(", ", judges.stream().map(Judge::model).toList())
                    + ")을 여러 번 불러(Haiku 1번 + terra 2번 등) 호출마다 감점을 정한 뒤 합침" + (repeat > 1 ? "(모델마다 " + repeat + "배로 호출)" : "")
                    + ". 남은 호출이 홀수면 다수결(가운데 값), 2개만 남으면 평균(소수점 버림), 1개만 남으면 그 판정을 씀. 근거(대화 턴, 파일) 없이 걸렸다고 한 판정은 감점하지 않음. 일부만 걸렸다고 하면 '판정 엇갈림'으로 표시");
            notes.add("프롬프트 버전: " + opt.version().id() + " (" + opt.version().name() + ")");
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("version", 2);
        report.put("attemptId", a.id());
        report.put("taskId", task.id());
        report.put("taskTitle", task.title());
        report.put("taskType", task.type());
        report.put("assistant", a.provider() + " / " + a.model());
        report.put("judgeModel", String.join(" + ", judges.stream().map(Judge::model).toList()));
        report.put("promptVersion", opt.version().id());
        report.put("scheme", additive ? AdditiveRubricService.ADDITIVE : AdditiveRubricService.DEDUCT);
        if (additive) {
            int resultPoints = results.containsKey("R") ? results.get("R").earned() : 0;
            report.put("result", Map.of("known", resultKnown, "ratio", round2(resultRatio), "g", round2(g),
                    "points", resultPoints, "max", AdditiveRubricService.RESULT_POINTS));
        }
        report.put("settings", Map.of("judgeRepeat", repeat, "judgeCalls", callCounts));
        report.put("startedAt", a.startedAt());
        report.put("submittedAt", a.submittedAt());
        report.put("durationSec", a.submittedAt() == null ? null : Duration.between(a.startedAt(), a.submittedAt()).toSeconds());
        report.put("chatTurns", turns.size());
        report.put("firstValidMinutes", firstValidMin == null ? null : round1(firstValidMin));
        report.put("timeLimitMinutes", timeLimitMin);
        report.put("total", total);
        report.put("max", RubricService.total());
        report.put("items", items);
        report.put("notes", notes);
        report.putAll(extras);
        long assistantIn = turns.stream().filter(t -> t.inputTokens() != null).mapToLong(ChatTurnStateDto::inputTokens).sum();
        long assistantOut = turns.stream().filter(t -> t.outputTokens() != null).mapToLong(ChatTurnStateDto::outputTokens).sum();
        Map<String, Object> tokens = new LinkedHashMap<>();
        tokens.put("assistant", Map.of("input", assistantIn, "output", assistantOut));
        for (Judge j : judges) {
            long[] t = judgeTokens.get(j.name());
            tokens.put("judge_" + j.name(), Map.of("model", j.model(), "input", t[0], "output", t[1], "cachedInput", t[2], "cacheWriteInput", t[3]));
        }
        report.put("tokens", tokens);
        report.put("judgeCalls", judgeCallList);
        if (shadow != null) report.put("agentShadow", shadow);
        report.put("transcript", turns.stream().map(t -> Map.of(
                "turn", t.turn(), "role", t.role(), "time", clock(a.startedAt(), t.at()), "text", t.text())).toList());
        return report;
    }

    private record ShadowRun(java.util.concurrent.Future<AgentShadowDto> future, GradeAgentService agent, String model) {}

    /** 에이전트가 이 시간(초) 안에 끝나지 않으면 기다리지 않고 채점을 마친다 (정의 파일의 예산 시간보다 넉넉히) */
    private static final int AGENT_WAIT_SECONDS = 360;

    /**
     * 그림자 에이전트를 시작한다. 꺼져 있거나(설정도 실험 옵션도 아님), 배치의 중간 단계이거나, 판정할 항목이 없으면 null.
     * 시작하는 중에 무엇이 틀려도 채점은 계속한다.
     */
    private ShadowRun startShadow(AttemptStateRepository src, String attemptId, Options opt, Calls calls, AttemptStateDto a, TaskDefDto task,
            List<Check> judgeChecks, List<ChatTurnStateDto> turns, List<JsonNode> events, Map<String, String> files) {
        GradeAgentService agent = gradeAgents == null ? null : gradeAgents.getIfAvailable();
        if (agent == null || !calls.agentAllowed() || !(opt.agent() || agent.enabledByConfig())) return null;
        try {
            List<String> codes = agent.checkCodes();
            List<Check> agentChecks = judgeChecks.stream().filter(c -> codes.contains(c.code())).toList();
            if (agentChecks.isEmpty()) return null;
            String ref = src instanceof com.pair.domain.attempt.repository.FileAttemptStateRepository ? "sample:" + attemptId : attemptId;
            // 제공 자료는 프롬프트에 넣지 않고 에이전트가 도구로 찾아 읽게 한다. 과제 설명, 숨은 정답, 체크 항목과 판정 기준만 준다
            String prefix = judgePrefix(task, agentChecks, null);
            List<String> questions = a.followUpQuestions() != null && !a.followUpQuestions().isEmpty() ? a.followUpQuestions() : task.followUps();
            GradeAgentService.EvidenceContext ctx = GradeAgentService.context(turns.stream().map(ChatTurnStateDto::turn).toList(), events.size(),
                    files.keySet(), questions == null ? 0 : questions.size());
            String judgeSystem = opt.version().judgeSystem();
            String model = opt.agentModel();
            java.util.concurrent.Future<AgentShadowDto> f = agentPool.submit(() -> agent.run(ref, prefix, judgeSystem, agentChecks, ctx, model));
            return new ShadowRun(f, agent, model);
        } catch (RuntimeException e) {
            log.warn("채점 에이전트를 시작하지 못함(채점은 계속): {} {}", attemptId, e.toString());
            return null;
        }
    }

    /** 에이전트 결과를 기다려 기존 판정과 비교한다. 실패해도 예외를 던지지 않는다. 그림자를 안 돌렸으면 null */
    private AgentShadowDto finishShadow(ShadowRun run, Map<String, CheckOutcome> results) {
        if (run == null) return null;
        AgentShadowDto shadow;
        try {
            shadow = run.future().get(AGENT_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            shadow = run.agent().failed(run.model(), null, e);
        } catch (Exception e) {
            run.future().cancel(true);
            Throwable cause = e instanceof java.util.concurrent.ExecutionException && e.getCause() != null ? e.getCause() : e;
            log.warn("채점 에이전트 결과를 받지 못함(채점은 계속): {}", cause.toString());
            shadow = run.agent().failed(run.model(), null, cause);
        }
        try {
            return run.agent().compare(shadow, results);
        } catch (RuntimeException e) {
            log.warn("채점 에이전트 결과 비교 실패(채점은 계속): {}", e.toString());
            return shadow;
        }
    }

    /** 같은 채점 모델을 여러 번 부를 때 호출마다 다른 이름(claude#2)을 붙인다. 토큰은 원래 모델 이름으로 모은다. */
    record Repeated(Judge base, int n) implements Judge {
        public String name() {
            return base.name() + "#" + n;
        }

        public String model() {
            return base.model();
        }

        public <T> Result<T> judge(String system, String cachedPrefix, String user, Class<T> type) {
            return base.judge(system, cachedPrefix, user, type);
        }
    }

    /** 응시와 관계없이 같은 앞부분(과제, 숨은 정답, 체크 항목). 프롬프트 캐시로 재사용된다. */
    String judgePrefix(TaskDefDto task, List<Check> checks, String reference) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 과제\n").append(task.title()).append(" (").append(task.isDev() ? "개발" : "비개발").append(")\n");
        task.description().forEach(d -> sb.append(d).append("\n"));
        sb.append("\n## 요구사항\n");
        task.requirements().forEach(r -> sb.append("- ").append(r).append("\n"));
        if (task.isDev()) {
            if (task.ticket() != null && task.ticket().acceptance() != null && !task.ticket().acceptance().isEmpty()) {
                sb.append("\n## 티켓 완료 조건\n");
                task.ticket().acceptance().forEach(l -> sb.append("- ").append(l).append("\n"));
            }
            sb.append("\n## 숨은 정답 설명 (응시자는 보지 못함)\n")
              .append(tasks.hiddenFiles(task.id()).getOrDefault("answer.md", "")).append("\n")
              .append("\n판정 이유(reason)에는 위 과제 글, 정답 설명, 응시 기록에 있는 내용만 쓴다. 이 과제에 없는 원인이나 이름을 지어내 따옴표로 짚지 않는다.\n");
        }
        if (!task.isDev()) {
            if (task.deliverable() != null) { // 응시자가 쓰는 산출물 형태: 판정 기준의 '산출물'이 가리키는 파일
                sb.append("\n## 산출물\n").append(task.deliverable().file()).append(" (").append(task.deliverable().kind()).append(")\n");
            }
            sb.append("\n## 숨은 체크리스트 (응시자는 보지 못함)\n")
              .append(tasks.hiddenFiles(task.id()).getOrDefault("checklist.md", "")).append("\n");
            String trap = tasks.trapNotes(task.id()); // AI 가 만든 과제만 있다(함정 설명, 근거 문장, 자료 위치)
            if (trap != null) sb.append(trap);
        }
        // 제공 자료를 통째로 넣는 경우: 같은 과제면 글이 똑같아(경로 순 고정) 프롬프트 캐시가 맞는다. 체크 목록보다 앞에 둔다.
        if (reference != null) sb.append("\n# 제공 자료 (수치 대조용)\n").append(reference);
        sb.append("\n# 판정할 체크 항목\n");
        for (Check c : checks) {
            sb.append("- ").append(c.code()).append(": ").append(c.label()).append("\n  판정 기준: ").append(c.judgeHint()).append("\n");
        }
        return sb.toString();
    }

    /** 응시마다 다른 뒷부분(대화, 이벤트, 파일, 후속 답변). */
    private String judgeBody(TaskDefDto task, List<Check> checks, String transcript, Map<String, String> files, String reference,
                             List<String> questions, List<String> answers, List<FollowUpMetaDto> meta, List<ChatTurnStateDto> turns,
                             String events, boolean additive, String hiddenSummary) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n# 대화 기록 (응시자는 AI가 대화창에 붙여 넣은 내용만 볼 수 있다는 것을 안내받았음)\n").append(transcript).append("\n");
        sb.append("# 응시 이벤트 요약 (저장, 빌드, 테스트 실행)\n").append(events).append("\n");
        sb.append("# 최종 제출 파일\n");
        Map<String, String> original = tasks.visibleFiles(task.id());
        files.forEach((path, content) -> {
            if (path.startsWith("logs/") || path.startsWith("자료/")) return;
            boolean changed = !content.equals(original.get(path));
            sb.append("## ").append(path).append(changed ? " (수정됨)" : " (원본 그대로)").append("\n```\n").append(content).append("\n```\n");
        });
        if (hiddenSummary != null) sb.append("\n# 최종 제출의 숨은 사례 실행 결과 (S1 판단용: 틀린 곳이 남았는지 본다)\n").append(hiddenSummary).append("\n");
        if (reference != null) sb.append("\n# 제공 자료 (수치 대조용)\n").append(reference);
        sb.append("\n# 후속 질문 답변\n");
        for (int i = 0; i < questions.size(); i++) {
            String ans = answers != null && i < answers.size() ? answers.get(i) : "";
            sb.append("후속 Q").append(i + 1).append(". ").append(questions.get(i)).append("\n");
            sb.append(followUpContext(meta, i, turns));
            sb.append("A. ").append(ans.isBlank() ? "(무응답)" : ans).append("\n\n");
        }
        sb.append("\n체크 항목마다(").append(String.join(", ", checks.stream().map(Check::code).toList()))
          .append(") code, violated, count, evidence, reason 을 채워 verdicts 배열로 답하세요.");
        if (additive) sb.append(" violated 는 그 행동이 보이면 true 입니다(S 로 시작하는 체크는 해당하면 true). 근거를 대지 못하면 false 입니다.");
        return sb.toString();
    }

    /** 이 응시의 대화에서 뽑은 후속 질문이면 질문 종류와 가리킨 턴 원문을 판정 입력에 붙인다(F2 판정용). 고정 질문이면 빈 글 */
    static String followUpContext(List<FollowUpMetaDto> meta, int index, List<ChatTurnStateDto> turns) {
        if (meta == null || index >= meta.size() || !meta.get(index).generated()) return "";
        FollowUpMetaDto m = meta.get(index);
        StringBuilder sb = new StringBuilder("(질문 종류: ").append(switch (String.valueOf(m.kind())) {
            case FollowUpMetaDto.DECISION -> "결정";
            case FollowUpMetaDto.CHECK -> "확인";
            default -> "한계";
        }).append(")\n");
        if (m.turn() != null && turns != null) {
            for (ChatTurnStateDto t : turns) {
                if (t.turn() != m.turn()) continue;
                String text = t.text() == null ? "" : t.text();
                sb.append("가리킨 턴 #T").append(pad(t.turn())).append(" 원문: ").append(text.length() > 1500 ? text.substring(0, 1500) + " (이하 생략)" : text).append("\n");
                break;
            }
        }
        return sb.toString();
    }

    /** 채점 모델이 검증 흐름(C1, P3)과 직접 편집 흐름(J3)을 볼 수 있게 이벤트를 짧게 요약한다. */
    public static String eventSummary(List<JsonNode> events, Instant start) {
        StringBuilder sb = new StringBuilder();
        for (JsonNode e : events) {
            String type = e.path("type").asText();
            if (!type.equals("run") && !type.equals("build") && !type.equals("save") && !type.equals("firstValid") && !type.equals("submit")
                    && !type.equals("aiEdit")) continue;
            String at;
            try {
                at = clock(start, Instant.parse(e.path("at").asText()));
            } catch (RuntimeException ex) {
                at = "?";
            }
            // 한글로 적어 채점 모델이 근거를 그대로 옮겨도 응시자에게 읽히게 한다(EvidenceFormatService 와 같은 표기)
            sb.append(at).append(" ");
            switch (type) {
                case "run" -> {
                    int failed = e.path("failed").asInt();
                    sb.append(e.path("compiled").asBoolean()
                            ? "실행: 공개 " + e.path("passed").asInt() + "개 통과" + (failed > 0 ? ", " + failed + "개 실패" : "")
                            : "실행: 컴파일 실패");
                }
                case "build" -> sb.append("빌드: ").append(e.path("compiled").asBoolean() ? "컴파일 성공" : "컴파일 실패");
                case "save" -> sb.append(e.path("path").asText()).append(" 저장 (").append(e.path("length").asInt()).append("자)");
                case "aiEdit" -> sb.append("#T").append(pad(e.path("turn").asInt())).append(" 수정 제안 ")
                        .append(e.path("action").asText().equals("apply") ? "적용" : "거절").append(" ").append(e.path("path").asText());
                case "firstValid" -> sb.append("첫 유효 결과");
                default -> sb.append("제출");
            }
            sb.append("\n");
        }
        return sb.isEmpty() ? "(기록 없음)\n" : sb.toString();
    }

    /**
     * 개발 과제의 첫 유효 결과: src/ 파일을 처음 저장한 뒤, 컴파일되고 테스트가 전부 통과한 첫 실행 시각.
     * 테스트를 추가했는지와는 따로 본다(테스트 추가는 D3 에서만 감점).
     */
    static Instant firstValidFromEvents(List<JsonNode> events) {
        boolean srcChanged = false;
        for (JsonNode e : events) {
            String type = e.path("type").asText();
            if (type.equals("save") && e.path("path").asText().startsWith("src/")) srcChanged = true;
            if (type.equals("run") && srcChanged && e.path("compiled").asBoolean() && e.path("failed").asInt() == 0
                    && e.path("passed").asInt() > 0) {
                try {
                    return Instant.parse(e.path("at").asText());
                } catch (RuntimeException ex) {
                    return null;
                }
            }
        }
        return null;
    }

    /** AI를 써야 판정할 수 있는 항목. AI를 안 쓰면 판정 체크를 하지 않고 U0, C0, K0, J0 으로 0점 처리한다. */
    static final Set<String> NEEDS_AI = Set.of("usage", "control", "decomposition", "delegation");

    /**
     * 채점 호출들의 판정을 합친다. 호출마다 감점을 정하고(근거를 대고 걸렸다고 하면 배점, D1은 개수 × 배점)
     * 호출 수가 홀수면 가운데 값(다수결), 짝수면 평균(소수점 버림)을 쓴다.
     * 예: Haiku 1번 + terra 2번이면 셋 중 둘 이상이 걸렸다고 할 때만 감점. 두 번이면 한쪽만 걸렸다고 할 때 절반 감점.
     * 호출이 실패해 빠지면 남은 호출만으로 같은 규칙을 쓴다.
     * 판정이 빠진 모델은 "안 걸림"(감점 0)으로 본다.
     */
    static CheckOutcome combine(Check c, Map<? extends Judge, Map<String, CheckVerdict>> byJudge) {
        List<JudgeView> views = new ArrayList<>();
        for (var e : byJudge.entrySet()) {
            CheckVerdict v = e.getValue().get(c.code());
            if (v == null) continue;
            views.add(new JudgeView(e.getKey().name(), e.getKey().model(), v.violated(), v.count(),
                    v.evidence() == null ? List.of() : v.evidence(), v.reason()));
        }
        if (views.isEmpty()) {
            return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), 0, "SKIPPED", List.of(), "채점 모델이 판정하지 않음", views);
        }
        List<JudgeView> withEvidence = views.stream().filter(v -> v.violated() && !v.evidence().isEmpty()).toList();
        List<Integer> each = new ArrayList<>();
        for (int i = 0; i < byJudge.size(); i++) each.add(0);
        for (int i = 0; i < withEvidence.size(); i++) {
            JudgeView v = withEvidence.get(i);
            each.set(i, c.code().equals("D1") ? Math.min(4 * c.points(), Math.max(1, v.count()) * c.points()) : c.points());
        }
        boolean majority = each.size() % 2 == 1;
        int deducted = majority ? each.stream().sorted().toList().get(each.size() / 2)
                : each.stream().mapToInt(Integer::intValue).sum() / each.size();
        List<String> ev = withEvidence.stream().flatMap(v -> v.evidence().stream()).distinct().toList();
        if (withEvidence.size() == byJudge.size()) {
            return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), deducted, "DEDUCTED", ev, withEvidence.getFirst().reason(), views);
        }
        if (!withEvidence.isEmpty()) {
            JudgeView v = withEvidence.getFirst();
            return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), deducted, "SPLIT", ev,
                    "판정 엇갈림: " + withEvidence.size() + "/" + byJudge.size() + " 판정만 걸렸다고 봐서 "
                            + (majority ? "다수결로 " + deducted + "점 감점. " : "평균(" + deducted + "점) 감점. ") + v.reason(), views);
        }
        var noEvidence = views.stream().filter(JudgeView::violated).findFirst();
        if (noEvidence.isPresent()) {
            return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), 0, "NO_EVIDENCE", List.of(),
                    "근거가 없어 감점하지 않음: " + noEvidence.get().reason(), views);
        }
        List<String> pev = views.stream().flatMap(v -> v.evidence().stream()).distinct().toList();
        return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), 0, "PASSED", pev, views.getFirst().reason(), views);
    }

    private static void addTokens(Map<String, long[]> acc, Judge j, Judge.Result<?> r) {
        long[] t = acc.get(j instanceof Repeated rp ? rp.base().name() : j.name());
        t[0] += r.inputTokens();
        t[1] += r.outputTokens();
        t[2] += r.cachedInputTokens();
        t[3] += r.cacheWriteTokens();
    }

    private static Check check(List<Check> checks, String code) {
        return checks.stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow();
    }

    private static CheckOutcome auto(List<Check> checks, String code, int deducted, String reason) {
        Check c = check(checks, code);
        return new CheckOutcome(code, c.label(), "AUTO", c.points(), deducted, deducted > 0 ? "DEDUCTED" : "PASSED", List.of(), reason);
    }

    private static CheckOutcome skipped(List<Check> checks, String code) {
        String reason = "AI를 쓰지 않아 판정하지 않음 (U0, C0, K0, J0)";
        Check c = check(checks, code);
        return new CheckOutcome(code, c.label(), c.method().name(), c.points(), 0, "SKIPPED", List.of(), reason);
    }

    /**
     * 대화 기록. 응시자 턴에 붙인 첨부는 본문에 없고 그 질문에 답한 AI 턴의 요청(request.messages 마지막 user 메시지의 &lt;attachment&gt; 블록)에만 있어서,
     * 응시자 턴 아래에 "첨부: 파일명" 줄로 적는다. 채점 모델이 무엇을 골라 붙였는지 볼 수 있게 한다.
     */
    public static String transcript(List<ChatTurnStateDto> turns, Instant start) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < turns.size(); i++) {
            ChatTurnStateDto t = turns.get(i);
            String text = "ai".equals(t.role()) && t.text().isBlank()
                    ? "[시스템 오류] AI 답변이 비어 있음 (추론 모델이 출력 한도 안에서 답을 끝내지 못함. 응시자 책임 아님)"
                    : t.text();
            sb.append("#T").append(pad(t.turn())).append(" ").append("user".equals(t.role()) ? "응시자" : "AI")
              .append(" ").append(clock(start, t.at())).append("\n").append(text).append("\n");
            if ("user".equals(t.role()) && i + 1 < turns.size()) {
                List<String> names = attachmentNames(turns.get(i + 1));
                if (!names.isEmpty()) sb.append("첨부: ").append(String.join(", ", names)).append("\n");
            }
            sb.append("\n");
        }
        return sb.isEmpty() ? "(대화 없음)\n" : sb.toString();
    }

    private static final java.util.regex.Pattern ATTACHMENT = java.util.regex.Pattern.compile("<attachment name=\"([^\"]*)\"(?: pages=\"([^\"]*)\")?>");

    /** 이 AI 턴이 답한 질문에 붙은 첨부 이름(쪽 범위가 있으면 "이름(1-2쪽)"). AI 턴이 아니거나 요청 원문이 없으면 빈 목록 */
    static List<String> attachmentNames(ChatTurnStateDto aiTurn) {
        if (!"ai".equals(aiTurn.role()) || aiTurn.request() == null || aiTurn.request().messages() == null) return List.of();
        List<ChatTurnStateDto.Message> messages = aiTurn.request().messages();
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatTurnStateDto.Message m = messages.get(i);
            if (!"user".equals(m.role()) || m.content() == null) continue;
            java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
            java.util.regex.Matcher matcher = ATTACHMENT.matcher(m.content());
            while (matcher.find()) {
                String name = matcher.group(1).replace("&quot;", "\"");
                names.add(matcher.group(2) == null ? name : name + "(" + matcher.group(2) + "쪽)");
            }
            return List.copyOf(names);
        }
        return List.of();
    }

    private static ItemResult deductItem(RubricService.Item item, List<Check> checks, Map<String, CheckOutcome> results) {
        List<CheckOutcome> list = new ArrayList<>();
        int deducted = 0;
        for (Check c : checks) {
            if (!c.item().equals(item.key())) continue;
            CheckOutcome r = results.get(c.code());
            if (r == null) continue;
            list.add(r);
            deducted += r.deducted();
        }
        return new ItemResult(item.key(), item.name(), item.max(), Math.max(0, item.max() - deducted), list);
    }

    /**
     * 가산식 항목 점수: 받은 점수(배점 - 못 받은 점수)의 합에 g(R)을 곱하고(결과 항목은 곱하지 않음) 큰 감점(S)을 뺀다.
     * 못 받은 점수(deducted)로 적어 두면 DB 의 항목 점수(배점 - 체크별 deducted 합)와 같아진다: g(R)로 줄어든 점수는 G 체크에 적는다.
     */
    static ItemResult additiveItem(RubricService.Item item, List<Check> checks, Map<String, CheckOutcome> results, double g) {
        List<CheckOutcome> list = new ArrayList<>();
        int raw = 0;
        int penalty = 0;
        for (Check c : checks) {
            if (!c.item().equals(item.key()) || AdditiveRubricService.isScale(c.code())) continue;
            CheckOutcome r = results.get(c.code());
            if (r == null) continue;
            list.add(r);
            if (AdditiveRubricService.isPenalty(c.code())) penalty += r.deducted();
            else raw += r.points() - r.deducted();
        }
        int scaled = AdditiveRubricService.scaled(item.key()) ? AdditiveRubricService.scale(raw, g) : raw;
        String scaleCode = AdditiveRubricService.SCALE_CODES.get(item.key());
        if (scaleCode != null) {
            list.add(new CheckOutcome(scaleCode, check(checks, scaleCode).label(), "AUTO", 0, raw - scaled, raw == scaled ? "PASSED" : "DEDUCTED", List.of(),
                    "받은 점수 " + raw + "점 x g(R) " + round2(g) + " = " + scaled + "점"));
        }
        return new ItemResult(item.key(), item.name(), item.max(), Math.max(0, scaled - penalty), list);
    }

    /**
     * 가산식 판정 합치기: 근거와 함께 "보인다"고 한 호출의 비율에 비례해 점수를 준다(전원이면 전체, 일부면 SPLIT, 없으면 0).
     * 큰 감점(S)도 해당한다고 한 비율에 비례해 깎되, 과반 미만이면 깎지 않는다. deducted 는 못 받은 점수(S 는 깎은 점수)다.
     * 반올림은 체크마다 한다(DB 가 체크별 deducted 합으로 항목 점수를 다시 계산하므로 정수로 맞춰 둔다).
     */
    static CheckOutcome combineAdditive(Check c, Map<? extends Judge, Map<String, CheckVerdict>> byJudge) {
        boolean penalty = AdditiveRubricService.isPenalty(c.code());
        int notShown = penalty ? 0 : c.points();
        int shownDeducted = penalty ? c.points() : 0;
        List<JudgeView> views = new ArrayList<>();
        for (var e : byJudge.entrySet()) {
            CheckVerdict v = e.getValue().get(c.code());
            if (v == null) continue;
            views.add(new JudgeView(e.getKey().name(), e.getKey().model(), v.violated(), v.count(),
                    v.evidence() == null ? List.of() : v.evidence(), v.reason()));
        }
        if (views.isEmpty()) {
            return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), notShown, "SKIPPED", List.of(), "채점 모델이 판정하지 않음", views);
        }
        List<JudgeView> withEvidence = views.stream().filter(v -> v.violated() && !v.evidence().isEmpty()).toList();
        List<String> ev = withEvidence.stream().flatMap(v -> v.evidence().stream()).distinct().toList();
        if (withEvidence.size() == byJudge.size()) {
            return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), shownDeducted, penalty ? "DEDUCTED" : "AWARDED", ev, withEvidence.getFirst().reason(), views);
        }
        if (!withEvidence.isEmpty()) {
            // 보인다고 한 비율에 비례해 반올림한다. 큰 감점은 과반 미만이면 깎지 않는다.
            int shown = withEvidence.size();
            int part = (int) Math.round((double) c.points() * shown / byJudge.size());
            boolean cut = penalty && shown * 2 > byJudge.size();
            int deducted = penalty ? (cut ? part : 0) : c.points() - part;
            String what = shown + "/" + byJudge.size() + " 판정만 " + (penalty ? "해당한다고" : "보인다고") + " 봐서 ";
            String result = penalty ? (cut ? part + "점을 깎음. " : "감점하지 않음. ") : part + "점을 줌. ";
            return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), deducted, "SPLIT", ev,
                    "판정 엇갈림: " + what + result + withEvidence.getFirst().reason(), views);
        }
        var noEvidence = views.stream().filter(JudgeView::violated).findFirst();
        if (noEvidence.isPresent()) {
            return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), notShown, "NO_EVIDENCE", List.of(),
                    "근거가 없어 " + (penalty ? "감점하지 않음: " : "점수를 주지 않음: ") + noEvidence.get().reason(), views);
        }
        List<String> pev = views.stream().flatMap(v -> v.evidence().stream()).distinct().toList();
        return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), notShown, penalty ? "PASSED" : "NOT_SHOWN", pev, views.getFirst().reason(), views);
    }

    private static final int CASE_LABEL_MAX = 40;

    /**
     * 숨은 사례의 한글 설명: "필수 사례 1: 입력 첫 줄" 꼴. 입력 파일 맨 위가 주석(#, //)이면 그 글을 쓰고, 아니면 첫 줄을 줄여 쓴다.
     * 기대 출력은 쓰지 않아 정답이 새지 않는다(입력은 응시자가 읽는 자료에도 나오는 값).
     */
    static String caseLabel(String name, String input) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(required|optional)_(\\d+)$").matcher(name);
        String kind = !m.matches() ? name : (m.group(1).equals("required") ? "필수 사례 " : "선택 사례 ") + m.group(2);
        String first = input == null ? "" : input.lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst().orElse("");
        boolean comment = first.startsWith("#") || first.startsWith("//");
        String text = comment ? first.replaceFirst("^(#|//)+\\s*", "") : first;
        if (text.isEmpty()) return kind;
        if (text.length() > CASE_LABEL_MAX) text = text.substring(0, CASE_LABEL_MAX) + "…";
        return kind + ": " + (comment ? text : "입력 " + text);
    }

    /** 판정 이유가 과제 자료나 응시 기록에 없는 말을 따옴표로 짚은 판정이 쓸 수 있는 글 전체(비교는 공백을 무시한다) */
    String judgeCorpus(TaskDefDto task, List<ChatTurnStateDto> turns, Map<String, String> files, AttemptStateDto a) {
        StringBuilder sb = new StringBuilder(task.title()).append('\n');
        task.description().forEach(d -> sb.append(d).append('\n'));
        task.requirements().forEach(r -> sb.append(r).append('\n'));
        if (task.ticket() != null) {
            TicketDto t = task.ticket();
            sb.append(t.title()).append('\n');
            for (List<String> part : List.of(nz(t.background()), nz(t.acceptance()), nz(t.links()))) part.forEach(s -> sb.append(s).append('\n'));
        }
        tasks.hiddenFiles(task.id()).values().forEach(v -> sb.append(v).append('\n'));
        tasks.visibleFiles(task.id()).values().forEach(v -> sb.append(v).append('\n'));
        files.values().forEach(v -> sb.append(v).append('\n'));
        turns.forEach(t -> sb.append(t.text()).append('\n'));
        nz(a.followUpQuestions()).forEach(s -> sb.append(s).append('\n'));
        nz(a.followUpAnswers()).forEach(s -> sb.append(s).append('\n'));
        nz(task.followUps()).forEach(s -> sb.append(s).append('\n'));
        return sb.toString();
    }

    private static <T> List<T> nz(List<T> l) {
        return l == null ? List.of() : l;
    }

    /**
     * 판정 이유가 corpus 에 없는 말을 따옴표로 짚으면(지어낸 원인이나 이름) 그 판정의 근거를 비운다: 보였다는 판정은 근거 없음(NO_EVIDENCE)이 된다.
     * @return 근거를 비운 판정 수
     */
    static int dropInventedEvidence(Map<Judge, Map<String, CheckVerdict>> byJudge, String corpus) {
        int dropped = 0;
        for (Map<String, CheckVerdict> m : byJudge.values()) {
            for (var e : m.entrySet()) {
                CheckVerdict v = e.getValue();
                if (!v.violated() || v.evidence() == null || v.evidence().isEmpty()) continue;
                if (AdditiveRubricService.unsupportedQuotes(v.reason(), corpus).isEmpty()) continue;
                e.setValue(new CheckVerdict(v.code(), true, v.count(), List.of(), "과제 자료에 없는 내용을 근거로 삼아 인정하지 않음: " + v.reason()));
                dropped++;
            }
        }
        return dropped;
    }

    /**
     * 판정이 근거로 든 대화 턴(#T07)이 실제 대화에 없거나 후속 질문(후속 Q3)이 실제 질문 수를 넘으면 그 근거를 뺀다.
     * 근거가 하나도 안 남은 판정은 근거 없음(NO_EVIDENCE)이 된다. 파일 이름 같은 다른 근거는 건드리지 않는다.
     * @return 근거가 하나도 안 남게 된 판정 수
     */
    static int dropUnknownReferences(Map<Judge, Map<String, CheckVerdict>> byJudge, Set<Integer> turnNumbers, int followUpCount) {
        int dropped = 0;
        for (Map<String, CheckVerdict> m : byJudge.values()) {
            for (var e : m.entrySet()) {
                CheckVerdict v = e.getValue();
                if (!v.violated() || v.evidence() == null || v.evidence().isEmpty()) continue;
                List<String> kept = v.evidence().stream().filter(ev -> referenceExists(ev, turnNumbers, followUpCount)).toList();
                if (kept.size() == v.evidence().size()) continue;
                if (kept.isEmpty()) {
                    e.setValue(new CheckVerdict(v.code(), true, v.count(), List.of(), "근거로 든 대화 턴이나 후속 질문이 실제로 없어 인정하지 않음: " + v.reason()));
                    dropped++;
                } else {
                    e.setValue(v.withEvidence(kept));
                }
            }
        }
        return dropped;
    }

    private static final java.util.regex.Pattern REF_TURN = java.util.regex.Pattern.compile("#T(\\d{1,4})");
    private static final java.util.regex.Pattern REF_FOLLOW_UP = java.util.regex.Pattern.compile("후속 Q(\\d{1,2})");

    /** 근거 한 줄이 가리키는 턴이나 후속 질문이 하나라도 실제로 있으면 true. 가리키는 것이 없는 근거(파일 이름 등)도 true */
    private static boolean referenceExists(String evidence, Set<Integer> turnNumbers, int followUpCount) {
        boolean hasRef = false;
        var turn = REF_TURN.matcher(evidence);
        while (turn.find()) {
            hasRef = true;
            if (turnNumbers.contains(Integer.parseInt(turn.group(1)))) return true;
        }
        var followUp = REF_FOLLOW_UP.matcher(evidence);
        while (followUp.find()) {
            hasRef = true;
            int q = Integer.parseInt(followUp.group(1));
            if (q >= 1 && q <= followUpCount) return true;
        }
        return !hasRef;
    }

    /**
     * 판정 체크 중 호출들의 판정이 엇갈린 체크(SPLIT)의 비율을 지표로 남긴다. 판정하지 않은 체크(SKIPPED)는 분모에서 뺀다.
     * 실제 운영 채점에서만 부른다(채점 툴의 실험 채점은 evaluate 만 부르므로 해당 없음).
     */
    private void recordSplitMetrics(String scheme, boolean dev, List<ItemResult> items) {
        List<CheckOutcome> judgedChecks = items.stream().flatMap(i -> i.checks().stream())
                .filter(o -> "JUDGE".equals(o.method()) && !"SKIPPED".equals(o.status())).toList();
        long split = judgedChecks.stream().filter(o -> "SPLIT".equals(o.status())).count();
        try {
            metrics.record(scheme, dev ? "dev" : "biz", judgedChecks.size(), split);
        } catch (RuntimeException e) {
            log.warn("채점 엇갈림 지표를 남기지 못했습니다: {}", e.getMessage());
        }
    }

    /** 숨은 사례 결과 요약(이름과 통과 여부만, 내용은 보이지 않음). 컴파일 실패나 결과 없음도 적는다 */
    static String hiddenSummary(boolean ran, List<CodeRunner.TestCase> tests, String unit) {
        if (!ran) return "최종 제출 코드를 컴파일하지 못했거나 실행 결과가 없음\n";
        if (tests.isEmpty()) return "숨은 " + unit + " 없음\n";
        long failed = tests.stream().filter(t -> !t.passed()).count();
        StringBuilder sb = new StringBuilder("숨은 " + unit + " " + (tests.size() - failed) + "/" + tests.size() + " 통과\n");
        for (CodeRunner.TestCase t : tests) {
            sb.append("- ").append(t.name().replaceFirst("^shop\\.HiddenOrderTest\\.", "")).append(": ").append(t.passed() ? "통과" : "실패").append("\n");
        }
        return sb.toString();
    }

    /** 설정(pair.scoring.follow-up-judged)이 꺼져 판정하지 않는 체크: 판정 호출에 넣지 않고 점수 0 */
    private static CheckOutcome notJudgedAdditive(Check c) {
        return new CheckOutcome(c.code(), c.label(), c.method().name(), c.points(), c.points(),
                "SKIPPED", List.of(), "후속 질문이 아직 응시별 질문이 아니라 판정하지 않음 (배점은 F1, F3에 나눔)");
    }

    /** 가산식에서 AI를 안 써서 판정하지 않은 체크: 가점 체크는 점수 없음(못 받은 점수 = 배점), 큰 감점은 없음 */
    private static CheckOutcome skippedAdditive(Check c) {
        return skippedAdditive(c, "AI를 쓰지 않아 판정하지 않음 (과정 점수 0)");
    }

    private static CheckOutcome skippedAdditive(Check c, String reason) {
        return new CheckOutcome(c.code(), c.label(), c.method().name(), c.points(), AdditiveRubricService.isPenalty(c.code()) ? 0 : c.points(),
                "SKIPPED", List.of(), reason);
    }

    /** 가산식의 자동 가점 체크(보였으면 점수) */
    private static CheckOutcome gainOutcome(Check c, boolean shown, String reason) {
        return new CheckOutcome(c.code(), c.label(), "AUTO", c.points(), shown ? 0 : c.points(), shown ? "AWARDED" : "NOT_SHOWN", List.of(), reason);
    }

    /** 가산식의 결과 체크(R): 결과 점수 result 만큼 받음 */
    private static CheckOutcome resultOutcome(List<Check> checks, int result, String reason) {
        Check c = check(checks, "R");
        return new CheckOutcome(c.code(), c.label(), "AUTO", c.points(), c.points() - result,
                result >= c.points() ? "AWARDED" : result <= 0 ? "NOT_SHOWN" : "PARTIAL", List.of(), reason);
    }

    /** 숨은 사례를 응시 파일(files)의 src/ 코드에 붙여 돌린다. 출력 비교형이면 기대 출력과 비교한 결과를 돌려준다 */
    private CodeRunner.RunResult runHidden(Map<String, String> files, Map<String, String> hiddenFiles, Map<String, String> visibleFiles) {
        // 출력 비교형(숨은 cases/*.in)은 숨은 파일에 코드가 없어 공개 파일에서 언어를 고른다
        boolean outputTask = OutputCases.isOutputTask(hiddenFiles.keySet());
        SourceLanguage language = SourceLanguage.of(outputTask ? visibleFiles.keySet() : hiddenFiles.keySet());
        Map<String, String> sources = new HashMap<>();
        files.forEach((k, v) -> {
            if (k.startsWith("src/") && language.isSource(k)) sources.put(k, v);
        });
        hiddenFiles.forEach((k, v) -> {
            if (!outputTask) sources.put("hidden/" + k, v);
            else if (OutputCases.isInput(k)) sources.put(k, v); // 기대 출력(.out)은 실행기에 보내지 않는다
        });
        CodeRunner.RunResult hr = runner.run(sources);
        return outputTask ? OutputCases.judge(hr, hiddenFiles, sources, false) : hr;
    }

    /** 시작 코드 그대로일 때 통과하는 숨은 사례 수. 과제 내용(공개, 숨은 파일)이 같으면 한 번만 샌드박스로 계산해 둔다 */
    private final Map<String, Integer> startPassCache = new ConcurrentHashMap<>();

    int startPassed(String taskId, Map<String, String> hiddenFiles, Map<String, String> visibleFiles) {
        String key = taskId + ":" + Objects.hash(hiddenFiles, visibleFiles);
        return startPassCache.computeIfAbsent(key, k -> {
            CodeRunner.RunResult hr = runHidden(visibleFiles, hiddenFiles, visibleFiles);
            boolean ran = hr.compiled() && !(hr.tests().isEmpty() && hr.failed() > 0);
            return ran ? (int) hr.tests().stream().filter(CodeRunner.TestCase::passed).count() : 0;
        });
    }

    private QuestionService.Rating questionRating(AttemptStateRepository src, AttemptStateDto a, TaskDefDto task) {
        Map<Integer, String> fileAnswers = src.questionAnswers(a.id());
        return fileAnswers != null ? questions.rateAnswers(task.id(), fileAnswers) : questions.rate(Long.parseLong(a.id()));
    }

    private static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }

    static String clock(Instant start, Instant at) {
        long s = Math.max(0, Duration.between(start, at).toSeconds());
        return String.format("%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    static String pad(int n) {
        return n < 10 ? "0" + n : String.valueOf(n);
    }

    static int countTests(Map<String, String> files) {
        int n = 0;
        for (var e : files.entrySet()) {
            if (!e.getKey().startsWith("test/")) continue;
            n += SourceLanguage.of(List.of(e.getKey())).countTests(e.getValue());
        }
        return n;
    }

    static boolean notesFilled(String notes) {
        return notes.lines().map(String::trim).anyMatch(l -> !l.isEmpty() && !l.startsWith("#"));
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private void logSummary(AttemptStateDto a, TaskDefDto task, int total, List<ItemResult> items) {
        StringBuilder sb = new StringBuilder("\n========== pAIr 채점 결과 ==========\n");
        sb.append("응시 ").append(a.id()).append(" | ").append(task.title()).append("\n");
        sb.append("총점 ").append(total).append(" / ").append(RubricService.total()).append("\n");
        for (ItemResult it : items) {
            sb.append(String.format("%s %d / %d%n", it.name(), it.score(), it.max()));
            for (CheckOutcome c : it.checks()) {
                if (c.deducted() > 0) sb.append(String.format("  %s -%d  %s%n", c.code(), c.deducted(), c.reason()));
            }
        }
        sb.append("리포트 위치: ").append(store.location(a.id())).append("\n");
        sb.append("====================================");
        log.info(sb.toString());
    }
}
