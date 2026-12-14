package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.global.config.TaskGenProperties;
import java.util.ArrayList;
import java.util.List;

/** 단계 호출 1번: 단계별 모델·추론 강도·출력 한도로 AI 를 부르고 토큰과 시간을 기록한다. Run 하나가 하나씩 쥔다 */
final class StageCallService {

    private final TaskGenAiService ai;
    private final TaskGenProperties props;
    private final boolean dev;
    private final JobCallService saved = JobCallService.current();
    private final List<StageUsageDto> usage = java.util.Collections.synchronizedList(new ArrayList<>());

    /** dev: DEV 직군이면 true, BIZ 면 false (직군마다 단계 모델이 다르다) */
    StageCallService(TaskGenAiService ai, TaskGenProperties props, boolean dev) {
        this.ai = ai;
        this.props = props;
        this.dev = dev;
    }

    <T> T call(TaskPipelineService.Stage stage, String system, String user, Class<T> type) {
        return call(stage, null, system, user, type);
    }

    /** 같은 단계를 입력마다 따로 동시에 부른다(결과 순서는 입력 순서). 한 호출이라도 실패하면 그 오류를 그대로 던진다 */
    <T> List<T> callParallel(TaskPipelineService.Stage stage, String system, List<String> users, Class<T> type) {
        if (users.size() <= 1) return users.stream().map(u -> call(stage, system, u, type)).toList();
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            List<java.util.concurrent.Future<T>> fs = users.stream().map(u -> pool.submit(() -> call(stage, system, u, type))).toList();
            List<T> out = new ArrayList<>();
            for (var f : fs) {
                try {
                    out.add(f.get());
                } catch (java.util.concurrent.ExecutionException e) {
                    if (e.getCause() instanceof RuntimeException re) throw re;
                    throw new IllegalStateException(e.getCause());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            return out;
        }
    }

    /** label 이 있으면 기록 이름이 "REVIEW:LEAK" 처럼 된다(검수 점검별 토큰) */
    <T> T call(TaskPipelineService.Stage stage, String label, String system, String user, Class<T> type) {
        T value = callModel(stage, label, system, user, type);
        return dev ? value : HanSlipService.fixedValue(value, type); // 비개발 글과 필러는 모두 여기를 지난다: 한글 낱말 속 한자 슬립은 코드가 바로 고친다
    }

    private <T> T callModel(TaskPipelineService.Stage stage, String label, String system, String user, Class<T> type) {
        TaskGenProperties.Stage cfg = props.stage(dev, stage.name());
        long started = System.nanoTime();
        TaskGenAiService.Output<T> out;
        String name = label == null ? stage.name() : stage.name() + ":" + label;
        String hash = null;
        int nth = 0;
        String cacheKey = cacheOff(stage, cfg.model()) ? com.pair.infra.ai.ModelClient.CacheHint.OFF_KEY : cacheKey(stage);
        if (saved != null) saved.throwIfCanceled(); // 단계 사이와 재시도 직전: 취소됐으면 다음 AI 호출을 보내지 않는다
        if (saved != null) {
            hash = JobCallService.hash(cfg.model(), cfg.effort(), cfg.maxTokens(), system, user, type.getName());
            nth = saved.nextNth(hash);
            var stored = saved.find(hash, nth);
            if (stored.isPresent()) {
                var value = saved.read(stored.get(), type);
                if (value.isPresent()) {
                    var c = stored.get();
                    var u = new StageUsageDto(name, cfg.model(), cfg.effort(), c.getInputTokens(), c.getOutputTokens(), 0, "", c.getVia(), c.getWaitedMs(), "", c.getCachedInputTokens(), c.getCacheWriteInputTokens());
                    usage.add(u);
                    saved.addCost(cost(props, u));
                    saved.markReused();
                    return value.get();
                }
            }
        }
        String directReason = "";
        String fallbackNote = "";
        long waitedMs = 0;
        BatchCallService window = saved == null ? null : saved.window();
        if (window != null) {
            if (!saved.directForRest() && window.deadlineTight(saved.deadlineAt(), stage)) saved.goDirectForRest(BatchCallService.DEADLINE);
            if (saved.directForRest()) {
                directReason = BatchCallService.DEADLINE;
            } else {
                var reply = window.submit(new BatchCallService.Request(saved.jobId(), stage.name(), label, hash, nth, cfg.model(), system, user, type,
                        cfg.maxTokens(), cfg.effort(), BatchCallService.isReview(stage), cacheKey));
                if (reply.answered()) {
                    var u = new StageUsageDto(name, cfg.model(), cfg.effort(), reply.inputTokens(), reply.outputTokens(), Math.round(reply.waitedMs() / 1000.0), "",
                            StageUsageDto.BATCH, reply.waitedMs(), "", reply.cachedInputTokens(), reply.cacheWriteTokens());
                    usage.add(u);
                    @SuppressWarnings("unchecked") T value = (T) reply.value();
                    saved.addCost(cost(props, u));
                    saved.save(hash, nth, stage.name(), label, cfg.model(), value, reply.inputTokens(), reply.outputTokens(), reply.cachedInputTokens(), reply.cacheWriteTokens(), StageUsageDto.BATCH, reply.waitedMs());
                    return value;
                }
                if (BatchCallService.CANCELED.equals(reply.fallback())) throw new com.pair.domain.taskgen.exception.JobCanceledException(saved.jobId());
                directReason = reply.fallback();
                waitedMs = reply.waitedMs();
                fallbackNote = reply.note() == null ? "" : reply.note();
                if (reply.inputTokens() + reply.outputTokens() > 0) { // 끊기거나 못 읽은 배치 호출도 돈이 들었다
                    var wasted = new StageUsageDto(name, cfg.model(), cfg.effort(), reply.inputTokens(), reply.outputTokens(), Math.round(reply.waitedMs() / 1000.0),
                            "", StageUsageDto.BATCH, reply.waitedMs(), directReason, reply.cachedInputTokens(), reply.cacheWriteTokens(), fallbackNote);
                    usage.add(wasted);
                    saved.addCost(cost(props, wasted));
                }
            }
        }
        try {
            out = com.pair.infra.ai.CacheScope.with(stage.name(), () -> ai.generate(cfg.model(), system, user, type, cfg.maxTokens(), cfg.effort(), cacheKey));
        } catch (com.pair.infra.ai.OutputLimitException e) {
            // 추론 강도를 낮춰도 출력 한도에서 끊김: 버린 토큰도 비용으로 남기고, 생성 단계면 단계 실패로 넘겨 그 단계부터 다시 만들게 한다(품질 게이트 단계는 예전처럼)
            usage.add(new StageUsageDto(name, cfg.model(), cfg.effort(), e.inputTokens(), e.outputTokens(), Math.round((System.nanoTime() - started) / 1e9), OUTPUT_LIMIT_FAILED));
            String msg = "[단계 " + name + ", " + cfg.model() + ", 출력 한도 " + cfg.maxTokens() + "] " + e.getMessage();
            if (GENERATION.contains(stage)) throw new com.pair.domain.taskgen.exception.StageOutputLimitException(stage.name(), msg, e);
            throw new com.pair.infra.ai.AiUnavailableException(msg);
        } catch (com.pair.infra.ai.AiUnavailableException e) {
            throw new com.pair.infra.ai.AiUnavailableException("[단계 " + name + ", " + cfg.model() + "] " + e.getMessage());
        } catch (IllegalStateException e) {
            if (e.getMessage() == null || !e.getMessage().contains("finish=length")) throw e;
            throw new IllegalStateException("[단계 " + name + ", " + cfg.model() + ", 출력 한도 " + cfg.maxTokens() + "] " + e.getMessage(), e);
        }
        var direct = new StageUsageDto(name, cfg.model(), cfg.effort(), out.inputTokens(), out.outputTokens(),
                Math.round((System.nanoTime() - started) / 1e9), out.effortLowered() ? OUTPUT_LIMIT_LOWERED : "", StageUsageDto.DIRECT, waitedMs, directReason,
                out.cachedInputTokens(), out.cacheWriteTokens(), fallbackNote);
        usage.add(direct);
        if (saved != null) {
            saved.addCost(cost(props, direct));
            saved.save(hash, nth, stage.name(), label, cfg.model(), out.value(), out.inputTokens(), out.outputTokens(), out.cachedInputTokens(), out.cacheWriteTokens(), StageUsageDto.DIRECT, waitedMs);
        }
        return out.value();
    }

    /** StageUsageDto.outputLimit 값: 추론 강도를 낮춰 다시 불러 받음 / 낮춰도 끊겨 단계 실패 */
    static final String OUTPUT_LIMIT_LOWERED = "lowered";
    static final String OUTPUT_LIMIT_FAILED = "failed";

    /** 출력 한도 끊김을 단계 실패로 넘기는 생성 단계(품질 게이트·점검 단계는 넘기지 않는다) */
    private static final java.util.Set<TaskPipelineService.Stage> GENERATION = java.util.EnumSet.of(TaskPipelineService.Stage.BLUEPRINT, TaskPipelineService.Stage.WRITING,
            TaskPipelineService.Stage.CODE, TaskPipelineService.Stage.QUESTIONS, TaskPipelineService.Stage.ANSWER, TaskPipelineService.Stage.CASES,
            TaskPipelineService.Stage.FILLER);

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    /** 단계 입력에 붙이는 JSON 글 */
    static String json(Object o) {
        try {
            return JSON.writeValueAsString(o);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 지금까지 부른 호출의 비용($) */
    double cost() {
        return cost(props, usage);
    }

    /**
     * OpenAI prompt_cache_key. 설계도는 모든 작업이 같은 시스템 앞부분을 쓰므로 직군별로 하나. BIZ 의 작성·문항·정답도 시스템 앞부분(작성은 약 4.3k 토큰)이
     * 입력의 대부분이라 단계별로 하나씩 나눠 쓴다(작업마다 키를 달면 다음 작업의 첫 호출이 못 맞춘다). 나머지는 같은 작업의 호출끼리 같은 서버로 가도록 작업마다 하나.
     * 작업 정보가 없으면(저장 안 하는 호출) 키를 달지 않는다
     */
    String cacheKey(TaskPipelineService.Stage stage) {
        if (stage == TaskPipelineService.Stage.BLUEPRINT) return dev ? "bp-dev" : "bp-biz";
        if (!dev && BIZ_SHARED_KEY_STAGES.contains(stage)) return "biz-" + stage.name().toLowerCase(java.util.Locale.ROOT);
        return saved == null ? null : saved.jobId();
    }

    /** 개발의 코드, 정답, 사례 단계: 입력의 앞부분(system)이 한 작업에서 한 번만 쓰여 캐시 읽기가 거의 없고 쓰기 값(1.25배)만 든다(Sonnet 시기 읽기 0~15%, 쓰기 18~33%) */
    private static final java.util.Set<TaskPipelineService.Stage> CACHE_OFF_DEV_STAGES = java.util.EnumSet.of(TaskPipelineService.Stage.CODE, TaskPipelineService.Stage.ANSWER,
            TaskPipelineService.Stage.CASES);

    /** Anthropic 모델로 부르는 개발 코드, 정답, 사례 단계면 캐시 표시를 끈다. 설계도와 글은 그대로(OpenAI 는 키로만 캐시하고 쓰기 값이 따로 없어 그대로) */
    boolean cacheOff(TaskPipelineService.Stage stage, String model) {
        return dev && CACHE_OFF_DEV_STAGES.contains(stage) && model != null && model.startsWith("claude-");
    }

    /** 시스템 앞부분이 모든 작업에서 같아 키를 나눠 쓰는 BIZ 단계 */
    private static final java.util.Set<TaskPipelineService.Stage> BIZ_SHARED_KEY_STAGES = java.util.EnumSet.of(TaskPipelineService.Stage.WRITING,
            TaskPipelineService.Stage.QUESTIONS, TaskPipelineService.Stage.ANSWER);

    static double cost(TaskGenProperties props, List<StageUsageDto> usage) {
        return usage.stream().mapToDouble(u -> cost(props, u)).sum();
    }

    /** 호출 1번의 실제 비용($): 토큰 × 가격(캐시에서 읽은 입력은 캐시 가격, 캐시에 쓴 입력은 1.25배), 배치는 50% */
    static double cost(TaskGenProperties props, StageUsageDto u) {
        return props.cost(u.model(), u.tokens()) * u.priceFactor();
    }

    List<StageUsageDto> usage() {
        synchronized (usage) {
            return List.copyOf(usage);
        }
    }
}
