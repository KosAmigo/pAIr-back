package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenFixOutcomeDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.entity.GenStep;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import com.pair.global.config.TaskGenProperties;
import com.pair.global.config.TaskReviewProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.function.Consumer;

/**
 * 과제 생성 순서(Template Method): 프롬프트 → AI 호출 → 검사 → (실패하면 실패 내용을 붙여 1번만 다시 생성) → 저장.
 * 하위 클래스는 프롬프트, 출력 형식, 검사 목록, 저장 방법만 정한다.
 */
@lombok.extern.slf4j.Slf4j
public abstract class TaskGeneratorService<D> {

    /**
     * 생성 프롬프트의 맨 앞에 붙는 핵심 정의와 과제 다섯 요소. 기준 문서(pAIr-docs 설계/좋은_과제_기준.md) 1장, 2장 E1~E5, Q3.
     * 프롬프트에서 '%' 를 쓰지 않는다(SYSTEM.formatted 로 합쳐진다).
     */
    static final String PURPOSE = """
            [과제의 목적] 사람이 판단할 지점과 AI 에 맡기면 좋은 지점이 섞여 있어서, 그것을 구별하고 AI 에 잘 지시하고 자료와 대조해 검증한 사람이 더 좋은 결과를 내는 과제를 만듭니다. \
            AI 가 혼자 풀 수 있어도 됩니다. 대신 AI 답을 그대로 받으면 놓치는 것(숨은 결함)이 있어야 하고, 꼼꼼히 대조하면 찾을 수 있어야 합니다. 그렇다고 AI 를 써도 못 풀 만큼 꼬아서 어렵게 만들면 안 됩니다.
            과제는 다섯 요소를 모두 갖습니다. \
            E1 맡길 거리(잘 지시하면 AI 가 빠르게 해내는 분량). \
            E2 판단 지점(모호한 요구나 트레이드오프처럼 사람이 정할 것. 정답이 하나가 아니어도 되지만 판단 근거가 자료에 있음). \
            E3 숨은 결함(AI 기본 답이 그럴듯하지만 자료나 테스트와 대조해야만 틀린 게 보이는 곳). \
            E4 검증 수단(대조할 자료, 돌려 볼 테스트가 과제 안에 있음). \
            E5 이해 확인 후속 질문(왜 그렇게 정했나, 조건이 바뀌면, 이대로 내보내겠나).
            """;

    /** 명세와 답 노출의 경계. 기준 문서 3장 '명세와 답 노출의 경계'(M1, M5). 양쪽 생성기가 같은 문장을 쓴다 */
    static final String BOUNDARY = """
            [명세와 답 노출의 경계] 줘도 되는 것은 무엇이 맞는 결과인지입니다(입력과 기대 출력의 예, 항상 성립해야 하는 조건, 현상과 재현 값, 측정 범위나 집계 정의 같은 사실). \
            주면 안 되는 것은 왜 틀렸는지와 어디를 어떻게 고칠지입니다(원인, 결함 위치, 고치는 방법, 계산 순서나 절차, "~해야 한다", "~해서는 안 된다", "~만으로 판단하지 않는다" 같은 지시. 문항 문구도 계산법을 지정하지 않습니다). \
            결함을 피하는 데 꼭 필요한 기대 결과(예: 끝나는 시각에 바로 시작하는 예약)는 여러 예 가운데 하나로 두고, 따로 떼어 규칙 문장으로 강조하지 않습니다(M3·E3: 숨은 결함을 피하는 기대 결과가 요구사항에 "각 구간 이름은 오름차순이다", "반환 건수는 n과 전체 중 작은 값이다" 같은 한 줄 규칙으로 적히면 결함이 숨겨지지 않은 것입니다. 이런 결과는 입력→기대 출력 예에서만 보이게 합니다). 규칙 문장("~하면 예외가 발생한다"), 원인 문장, "~하지 않는다"·"~로 잡히지 않는다" 꼴, 값을 합치는 방법(차이, 비율, 가중치)은 쓰지 않습니다. 정의는 무엇을 세는지(대상과 범위)까지만 쓰고, 두 대상이 서로 다르다고 직접 짚는 문장("A와 B는 다르다")과 "원인:" 표지도 쓰지 않습니다.
            """;

    public static final String STEP_GENERATING = "생성 중";
    public static final String STEP_CHECKING = "확인 중";
    public static final String STEP_REGENERATING = "다시 생성 중";
    public static final String STEP_SAVING = "저장 중";

    /** 생성 결과. passed 는 모든 검사 통과 여부 */
    public record Outcome(String taskCode, boolean passed, int attempts, List<GenCheckResultDto> checks) {}

    /** _gen/report.json 내용 (설계 7장) */
    public record GenReport(String model, int attempts, long seconds, long inputTokens, long outputTokens,
            boolean passed, TaskGenRequest form, List<GenCheckResultDto> checks, String retryError,
            java.util.Map<String, Object> details, List<AttemptLog> attemptLog) {
        /** 시도별 기록 없이 만든다(테스트·옛 코드용) */
        public GenReport(String model, int attempts, long seconds, long inputTokens, long outputTokens,
                boolean passed, TaskGenRequest form, List<GenCheckResultDto> checks, String retryError,
                java.util.Map<String, Object> details) {
            this(model, attempts, seconds, inputTokens, outputTokens, passed, form, checks, retryError, details, List.of());
        }
    }

    /**
     * 시도 1번의 기록(report.json 의 attemptLog). 마지막 시도 검사만 report 의 checks 에 남으므로,
     * 앞 시도가 왜 실패해 다시 만들었는지 여기서 본다. problems 는 통과하지 못한 검사(fail 과 warn 모두, level 로 구분)
     */
    public record AttemptLog(int number, boolean passed, long seconds, List<Problem> problems) {}

    /** 통과하지 못한 검사 1개의 이름과 짧은 설명(최대 200자) */
    public record Problem(String name, String level, String detail) {}

    /** 확인이 모두 끝난 뒤 최종 결과에 덧붙이는 검사·자료. files 는 저장 때 함께 올린다 */
    public record Extra(List<GenCheckResultDto> checks, java.util.Map<String, Object> details, java.util.Map<String, String> files) {
        public static final Extra NONE = new Extra(List.of(), java.util.Map.of(), java.util.Map.of());
    }

    private final TaskGenAiService ai;
    private final TaskGenProperties props;
    /** 단계별 생성(기본). null 이거나 pair.taskgen.pipeline=oneshot 이면 옛 방식(한 번에 과제 전체) */
    private final TaskPipelineService<D> pipeline;

    protected TaskGeneratorService(TaskGenAiService ai, TaskGenProperties props) {
        this(ai, props, null);
    }

    protected TaskGeneratorService(TaskGenAiService ai, TaskGenProperties props, TaskPipelineService<D> pipeline) {
        this.ai = ai;
        this.props = props;
        this.pipeline = pipeline;
    }

    private boolean staged() {
        return pipeline != null && props.staged();
    }

    /** 옛 방식: 한 번의 호출이 과제 전체를 쓰고, 실패하면 실패 내용을 붙여 처음부터 다시 쓴다 */
    private final class OneShotRun implements TaskPipelineService.Run<D> {
        private final TaskGenRequest form;
        private final String system;
        private long in, out;

        OneShotRun(TaskGenRequest form) {
            this.form = form;
            this.system = system(form);
        }

        private D call(List<GenCheckResultDto> failed) {
            TaskGenAiService.Output<D> o = ai.generate(props.model(), system, user(form, failed), draftType());
            in += o.inputTokens();
            out += o.outputTokens();
            return o.value();
        }

        @Override
        public D create(Consumer<GenStepDto> onStep) {
            onStep.accept(new GenStepDto(null, STEP_GENERATING, 1, null, List.of()));
            return call(List.of());
        }

        @Override
        public D redo(List<GenCheckResultDto> failed, Consumer<GenStepDto> onStep) {
            onStep.accept(new GenStepDto(null, STEP_REGENERATING, 1, null, List.of()));
            return call(failed);
        }

        @Override
        public List<GenCheckResultDto> checks() {
            return List.of();
        }

        @Override
        public List<com.pair.domain.taskgen.dto.StageUsageDto> usage() {
            return List.of(new com.pair.domain.taskgen.dto.StageUsageDto("ONESHOT", props.model(), props.effort(), in, out, 0));
        }

        @Override
        public List<String> redone() {
            return List.of();
        }
    }

    /** 단독 풀이를 건너뛴 결과 */
    protected static Extra skip(String why) {
        return new Extra(List.of(SoloSolveService.skipped(why)), Map.of(), Map.of());
    }

    protected abstract String system(TaskGenRequest form);

    /** failed: 앞선 시도에서 실패한 검사들. 첫 시도는 빈 목록 */
    protected String user(TaskGenRequest form, List<GenCheckResultDto> failed) {
        StringBuilder sb = new StringBuilder();
        sb.append("제한 시간: ").append(form.minutes()).append("분\n")
                .append("주제: ").append(form.topic()).append('\n')
                .append("함정: ").append(form.trap()).append('\n')
                .append("위 조건으로 과제를 만들어 주세요.");
        if (!failed.isEmpty()) {
            sb.append("\n\n앞서 만든 과제는 자동 확인에서 아래 검사에 실패했습니다. 이 문제를 고쳐 과제를 처음부터 다시 만들어 주세요.");
            for (GenCheckResultDto c : failed) sb.append("\n- ").append(c.name()).append(": ").append(c.detail());
        }
        return sb.toString();
    }

    protected abstract Class<D> draftType();

    /** 이 Draft 에 대한 검사 목록 (실행 결과를 검사끼리 나눠 쓰도록 Draft 마다 새로 만든다) */
    protected abstract List<GenCheckService<D>> checks(TaskGenRequest form, D draft);

    /** report.json 에 더 남길 내용 (예: 비개발 함정 정보) */
    protected java.util.Map<String, Object> details(D draft) {
        return java.util.Map.of();
    }

    /**
     * 시도마다(첫 생성, 다시 생성) 다른 검사가 끝난 뒤 그 Draft 와 검사 결과를 보고 덧붙일 검사·자료를 만든다. 기본은 없음. 던지지 않는다.
     * 여기서 만든 fail 검사는 다시 생성을 일으킨다(지금 쓰는 참고 지표 AI 단독 풀이는 fail 을 만들지 않는다. 비용이 큰 검사를 다른 검사가 통과한 뒤에만 돌릴 때 쓴다)
     */
    protected Extra afterChecks(TaskGenRequest form, D draft, List<GenCheckResultDto> results) {
        return Extra.NONE;
    }

    /** 진행 단계를 알릴 수 있는 afterChecks. 기본은 단계 알림 없이 위 메서드를 부른다 */
    protected Extra afterChecks(TaskGenRequest form, D draft, List<GenCheckResultDto> results, Consumer<GenStepDto> onStep) {
        return afterChecks(form, draft, results);
    }

    /** 최종 검사 결과로 볼 때 저장해도 되는가. false 면 아무것도 저장하지 않고 code 없이 끝낸다(기본은 항상 저장) */
    protected boolean storable(List<GenCheckResultDto> results) {
        return true;
    }

    /** extraFiles 가 있는 하위 클래스만 덮어쓴다 */
    protected String save(TaskGenRequest form, D draft, GenReport report, long adminId, java.util.Map<String, String> extraFiles) {
        return save(form, draft, report, adminId);
    }

    /** Draft 에서 모델이 정한 역량(검증 전 값) */
    protected abstract List<String> draftCompetencies(D draft);

    /** 한 트랜잭션으로 저장하고 과제 code 를 돌려준다 */
    protected abstract String save(TaskGenRequest form, D draft, GenReport report, long adminId);

    /** 품질 게이트 검사 점검 하나의 입력. 이 직군에 안 맞으면 null */
    String checkInput(TaskReviewService.Check check, TaskGenRequest form, BlueprintDto bp, D draft) {
        return null;
    }

    /** 일관성 에이전트가 읽을 글(응시자에게 보이는 것). 이 직군이 에이전트를 안 쓰면 null */
    protected com.pair.domain.agent.dto.ReviewMaterialDto reviewMaterial(BlueprintDto bp, D draft) {
        return null;
    }

    private ConsistencyAgentService consistencyAgent;

    /** 일관성 검수 에이전트(스위치 pair.taskgen.review.consistency). 없으면(테스트가 직접 만든 생성기) 기존 방식만 쓴다 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setConsistencyAgent(ConsistencyAgentService consistencyAgent) {
        this.consistencyAgent = consistencyAgent;
    }

    private GenFixService genFix;

    /** 생성 중 에이전트 수정(스위치 pair.taskgen.fix-mode.*). 없거나 꺼져 있으면 기존 다시 쓰기만 쓴다 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setGenFix(GenFixService genFix) {
        this.genFix = genFix;
    }

    /** 정답 키 점검 위반에서 버릴 것을 거른다(직군별). 기본은 그대로 */
    protected List<Violation> keyViolations(BlueprintDto bp, D draft, List<Violation> violations) {
        return violations;
    }

    /** 품질 게이트 검사(답 노출·정답 키·테스트 근거·다른 풀이)를 하는 직군인가. false 면 코드 검사만 한다 */
    protected boolean reviewable() {
        return false;
    }

    protected boolean devTrack() {
        return false;
    }

    /** E6·M6 관련 적은 자료의 응시자에게 보이는 글(경로 → 글). 단계별 생성의 Dev/Biz 하위 클래스가 채운다. 없으면 빈 맵 */
    protected Map<String, String> fillerTexts(D draft, BlueprintDto bp) {
        return Map.of();
    }

    /** "다른 풀이" 점검: 검수자가 낸 풀이를 숨은 테스트로 실제로 돌려 떨어지면 위반으로 돌려준다(DEV). notes 는 report 용 */
    protected ReviewExtra altRun(D draft, List<DevDraftDto.FileDraft> alt) {
        return new ReviewExtra(List.of(), Map.of());
    }

    protected record ReviewExtra(List<Violation> violations, Map<String, Object> notes) {}

    /** 다시 만들기 예산(글·테스트·설계도부터 횟수와 상한)과 비용 어림은 {@link RegenBudgetService} */
    static final String COST_CAP_CHECK = "비용 상한";
    /** 다시 만들어도 같은 이유로 실패해 남은 시도를 쓰지 않고 멈춤(RegenBudgetService.sameFailureAgain) */
    static final String SAME_FAIL_CHECK = "같은 실패 반복";
    static final String STEP_REVIEW = "품질 게이트 검사 중";
    public static final String STEP_FINAL_FIXING = "마무리 수정 중";
    /** 마무리 수정 뒤 AI 검사(품질 게이트, AI 단독 풀이)를 다시 돌리지 않았다는 경고 */
    static final String FINAL_FIX_UNVERIFIED = "마무리 수정 뒤 AI 검사를 돌리지 않음";
    public static final String STEP_SOLO = "AI 단독 풀이 중";
    static final String GATE_SKIPPED = "품질 게이트 검사 호출 실패";
    private static final String CREDIT_SHORT = "크레딧이 부족합니다";

    /**
     * 크레딧이 바닥나 검사(답 노출 품질 게이트, 정답 키 점검, AI 단독 풀이)를 못 한 과제는 통과로 저장하지 않고 실패로 끝낸다.
     * 14차 regional-donor-review 가 검사 호출 실패를 경고로 남긴 채 "통과"로 저장돼 첫 시도 통과 수와 검수 대상이 부풀었다
     */
    static void failIfCreditShort(List<GenCheckResultDto> checks) {
        for (GenCheckResultDto c : checks) {
            if (c.detail() != null && c.detail().contains(CREDIT_SHORT)) {
                throw new com.pair.infra.ai.AiUnavailableException("AI 크레딧이 부족해 검사를 끝내지 못했습니다. 크레딧을 충전한 뒤 다시 시도하세요. (" + c.name() + ": " + clip(c.detail()) + ")");
            }
        }
    }
    static final String RESTART_CHECK = "설계도부터 다시 만듦";
    static final String WARN_CHECK = "일관성·품질 경고";

    private static boolean allPassed(List<GenCheckResultDto> results) {
        return results.stream().noneMatch(GenCheckResultDto::needsRegeneration);
    }

    /** 품질 게이트 1번의 실행 결과 */
    record GateRun(TaskReviewService.Gate gate, GenCheckResultDto result, List<Violation> warnings, int dropped, Map<String, Object> notes) {}

    /** 게이트 호출이 예외로 실패하면 한 번만 더 시도한다(일시적 오류가 과제를 미확인으로 만들지 않게). 크레딧 부족은 다시 해도 같아 바로 던진다 */
    private List<GateRun> runGatesOnce(TaskReviewService reviewer, TaskGenRequest form, BlueprintDto bp, D draft, boolean backingChecked) {
        try {
            return runGates(reviewer, form, bp, draft, backingChecked);
        } catch (RuntimeException e) {
            if (e.getMessage() != null && e.getMessage().contains(CREDIT_SHORT)) throw e;
            log.warn("품질 게이트 호출 실패, 한 번 다시 시도: {}", e.getMessage());
            return runGates(reviewer, form, bp, draft, backingChecked);
        }
    }

    private List<GateRun> runGates(TaskReviewService reviewer, TaskGenRequest form, BlueprintDto bp, D draft, boolean backingChecked) {
        List<GateRun> out = new ArrayList<>();
        for (TaskReviewService.Gate g : TaskReviewService.gates(devTrack())) {
            if (g.check() == TaskReviewService.Check.FILLER && !props.materialGate()) continue;
            if (g.check() == TaskReviewService.Check.BACKING && backingChecked) continue; // 사례 단계 직후에 이미 통과했다
            String input = g.check() == TaskReviewService.Check.FILLER ? TaskReviewService.fillerInput(bp, fillerTexts(draft, bp)) : checkInput(g.check(), form, bp, draft);
            if (input == null) continue;
            List<Violation> violations;
            int dropped = 0;
            Map<String, Object> notes = Map.of();
            if (g.check() == TaskReviewService.Check.ALT) {
                ReviewExtra x = altRun(draft, reviewer.alternative(input));
                violations = x.violations();
                notes = x.notes();
            } else {
                TaskReviewService.Findings f = reviewer.run(g.check(), g.stage(), input);
                violations = g.check() == TaskReviewService.Check.ANSWER_KEY ? keyViolations(bp, draft, f.violations()) : f.violations();
                dropped = f.dropped() + f.violations().size() - violations.size();
            }
            GateRun run = new GateRun(g, TaskReviewService.result(g, violations), violations.stream().filter(v -> !v.mustFix()).toList(), dropped, notes);
            out.add(run);
            if (!run.result().ok()) break; // 품질 게이트 하나가 실패하면 나머지는 돌리지 않는다(다시 만들면 결과가 바뀌므로 비용만 든다)
        }
        if (out.stream().allMatch(g -> g.result().ok())) consistencyGate(bp, draft).ifPresent(out::add); // 다른 게이트를 모두 통과한 과제에만(비용)
        return out;
    }

    /** 마무리 수정본에 답 노출 게이트(첫 게이트 하나)를 다시 돌린다. 통과하면 null, 걸렸거나 호출이 실패해 확인하지 못했으면 이유 */
    private String leakAfterFix(TaskReviewService reviewer, TaskGenRequest form, BlueprintDto bp, D fixed) {
        TaskReviewService.Gate g = TaskReviewService.gates(devTrack()).getFirst();
        try {
            String input = checkInput(g.check(), form, bp, fixed);
            if (input == null) return null;
            TaskReviewService.Findings f = reviewer.run(g.check(), g.stage(), input);
            GenCheckResultDto r = TaskReviewService.result(g, f.violations());
            return r.ok() ? null : "고친 글에서 " + g.name() + " 실패: " + clip(r.detail());
        } catch (RuntimeException e) {
            log.warn("마무리 수정본 답 노출 재검사 실패(수정본을 쓰지 않는다): {}", e.getMessage());
            return "답 노출 재검사를 하지 못함: " + clip(e.getMessage());
        }
    }

    /** 일관성 검수 모드 gate(개발): 에이전트가 확정한 모순이 있으면 실패. 에이전트 오류, 예산 초과, 판정 없음은 통과. 이 직군이 gate 가 아니면 없다 */
    private java.util.Optional<GateRun> consistencyGate(BlueprintDto bp, D draft) {
        if (consistencyAgent == null || !TaskReviewProperties.GATE.equals(consistencyAgent.mode(devTrack()))) return java.util.Optional.empty();
        com.pair.domain.agent.dto.ReviewMaterialDto material = reviewMaterial(bp, draft);
        if (material == null) return java.util.Optional.empty();
        ConsistencyAgentService.Result r = consistencyAgent.run(devTrack(), bp, material);
        StageUsageDto usage = new StageUsageDto("REVIEW:CONSISTENCY_AGENT", r.model(), r.effort(), r.inputTokens(), r.outputTokens(), r.millis() / 1000);
        recordUsage(usage);
        Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("model", r.model());
        notes.put("costUsd", StageCallService.cost(props, usage));
        notes.put("decided", r.decided());
        notes.put("reason", r.reason());
        notes.put("dropped", r.dropped());
        notes.put("steps", r.steps());
        notes.put("toolCalls", r.toolCalls());
        notes.put("runId", r.runId());
        TaskReviewService.Gate gate = new TaskReviewService.Gate(TaskPipelineService.CONSISTENCY_GATE, TaskReviewService.Check.CONSISTENCY, Stage.REVIEW);
        return java.util.Optional.of(new GateRun(gate, ConsistencyAgentService.gateResult(r), List.of(), r.dropped(), notes));
    }

    public final Outcome generate(TaskGenRequest form, long adminId, Consumer<GenStepDto> onStep) {
        EXTRA_USAGE.set(new ArrayList<>());
        EXTRA_COST.set(u -> StageCallService.cost(props, u));
        RUN_TALLY.set(new long[3]);
        try {
            return generateInner(form, adminId, onStep);
        } finally {
            EXTRA_USAGE.remove();
            EXTRA_COST.remove();
            RUN_TALLY.remove();
            LATER_BUDGET.remove();
        }
    }

    private static final ThreadLocal<LanguageVariantService.Budget> LATER_BUDGET = new ThreadLocal<>();

    /** afterChecks 안에서 쓸 수 있는 남은 예산(이 작업의 비용 상한 - 지금까지 쓴 비용)과 호출 비용 계산. generate 밖(테스트)에서 부르면 제한 없음 */
    protected static LanguageVariantService.Budget laterBudget() {
        LanguageVariantService.Budget b = LATER_BUDGET.get();
        return b == null ? LanguageVariantService.Budget.UNLIMITED : b;
    }

    /** 코드 실행 1번의 기록(생성기 전용 실행 장치가 부른다): 줄 서서 기다린 밀리초와 실제 실행 밀리초. 이 생성 작업의 report timing 에 합쳐진다 */
    static void recordRun(long waitMillis, long runMillis) {
        long[] t = RUN_TALLY.get();
        if (t == null) return;
        t[0]++;
        t[1] += waitMillis;
        t[2] += runMillis;
    }

    private static final ThreadLocal<long[]> RUN_TALLY = new ThreadLocal<>();

    /** 검사 안에서 부른 모델(BIZ 풀이 검사 등)의 토큰을 이 생성 작업의 report 에 남긴다 */
    protected static void recordUsage(StageUsageDto usage) {
        List<StageUsageDto> l = EXTRA_USAGE.get();
        if (l == null) return;
        l.add(usage);
        // report 에 남기는 호출은 작업 비용(task_gen_jobs.cost_usd)에도 같이 더한다: 예전에는 report 합계보다 작업 비용이 적게 기록됐다
        var price = EXTRA_COST.get();
        if (price != null) JobCallService.addCurrentCost(price.applyAsDouble(usage));
    }

    private static final ThreadLocal<java.util.function.ToDoubleFunction<StageUsageDto>> EXTRA_COST = new ThreadLocal<>();

    private static final ThreadLocal<List<StageUsageDto>> EXTRA_USAGE = new ThreadLocal<>();

    /**
     * 생성 → (코드 검사 → 품질 게이트 검사) → 실패하면 실패를 낸 단계만 다시 → 품질 게이트 전체를 처음부터 다시. 예산이 다하면 이유와 함께 저장한다.
     * AI 가 글을 고치지 않는다(설계 2장): 고치는 단계가 없고, 기계적 수정은 조립 코드가 한다.
     * 예산·비용 어림은 RegenBudgetService, report details 조립은 GenReportService 가 맡는다
     */
    private Outcome generateInner(TaskGenRequest form, long adminId, Consumer<GenStepDto> notify) {
        long started = System.nanoTime();
        var attemptNo = new java.util.concurrent.atomic.AtomicInteger(1); // 알림에 붙일 시도 번호와, 다시 도는 만들기 단계(처음엔 없음)
        var redoKeys = new java.util.concurrent.atomic.AtomicReference<List<GenStep>>(List.of());
        Consumer<GenStepDto> onStep = s -> notify.accept(s.with(attemptNo.get(), redoKeys.get()));
        boolean staged = staged();
        TaskPipelineService.Run<D> run = staged ? pipeline.start(form) : new OneShotRun(form);
        StageCallService reviewCalls = new StageCallService(ai, props, devTrack());
        TaskReviewService reviewer = new TaskReviewService(reviewCalls);
        boolean gated = staged && reviewable();
        JobCallService job = JobCallService.current();
        boolean nowMode = job != null && job.window() == null; // 작업 없이 부른 테스트·배치 창구가 있는 배치 작업은 배수 없음
        double baseCap = props.costCap(devTrack(), form.minutes());
        RegenBudgetService budget = new RegenBudgetService(props, baseCap * props.capMultiplier(nowMode), baseCap, nowMode ? "NOW" : "BATCH");

        List<AttemptLog> attemptLog = new ArrayList<>();
        List<Map<String, Object>> gateRounds = new ArrayList<>();
        List<Map<String, Object>> regenerations = new ArrayList<>();
        List<Map<String, Object>> outputLimitLog = new ArrayList<>();
        List<Map<String, Object>> finalFixLog = new ArrayList<>();
        String retryError = null;
        boolean gateSkipped = false;
        int attempts = 1;
        long[] attemptStarted = {System.nanoTime()}; // 이번 시도를 시작한 때
        double[] attemptSpent = {0}; // 이번 시도를 시작할 때까지 쓴 비용($)
        boolean sentenceFixTried = false; // 이번 시도에서 걸린 문장만 고치기를 이미 했는가
        // 설계도 형식 실패가 부분 수정 뒤에도 남으면 글, 코드, 문항을 만들지 않고 바로 설계도를 처음부터 다시 받는다(조기 재시작 예산 1번을 쓰고, 일반 재시작 예산은 건드리지 않는다)
        run.earlyRestart(problems -> {
            if (!budget.canEarlyRestart()) return false;
            budget.useEarlyRestart();
            regenerations.add(discarded(regenerations.size() + 1, "blueprint", List.of(Stage.BLUEPRINT.name()),
                    List.of(Map.<String, Object>of("name", TaskPipelineService.BLUEPRINT_CHECK, "detail", clip(String.join(" / ", problems)))),
                    attemptStarted[0], spent(run, reviewCalls) - attemptSpent[0]));
            attemptStarted[0] = System.nanoTime();
            attemptSpent[0] = spent(run, reviewCalls);
            return true;
        });
        // 첫 생성이 실패하면 예외를 그대로 던지고 저장하지 않는다. 단, 출력 한도 끊김은 예산 안에서 그 단계부터 이어 만든다
        D draft = withResume(run, () -> run.create(onStep), onStep, budget, outputLimitLog);
        double createCost = StageCallService.cost(props, run.usage());
        List<GenCheckResultDto> results;
        List<GateRun> gates;
        while (true) {
            double checkStart = spent(run, reviewCalls);
            onStep.accept(GenStepDto.of(GenStep.CODE_CHECK, STEP_CHECKING));
            results = runChecks(form, draft, run);
            gates = List.of();
            Map<String, Object> round = new LinkedHashMap<>();
            round.put("attempt", attempts);
            round.put("codeChecksFailed", results.stream().filter(GenCheckResultDto::needsRegeneration).map(GenCheckResultDto::name).toList());
            if (gated && allPassed(results)) { // 코드 검사를 통과한 뒤에만 AI 품질 게이트를 돈다(비용)
                onStep.accept(GenStepDto.of(GenStep.GATE, STEP_REVIEW));
                try {
                    gates = runGatesOnce(reviewer, form, run.blueprint(), draft, run.backingChecked());
                    round.put("gates", GenReportService.gateRecords(gates));
                } catch (RuntimeException e) { // 한 번 더 해도 호출이 실패하면 과제를 버리지 않되 통과로 저장하지도 않는다(미확인)
                    retryError = "품질 게이트 검사 호출 실패: " + e.getMessage();
                    gateSkipped = true;
                    round.put("gates", "호출 실패: " + e.getMessage());
                }
            } else if (gated) {
                round.put("gates", "코드 검사가 실패해 돌리지 않음");
            }
            if (allPassed(results) && !gateSkipped && gates.stream().allMatch(g -> g.result().ok() || g.result().unverified())) {
                if (soloInChecks()) onStep.accept(GenStepDto.of(GenStep.SOLO, STEP_SOLO));
                List<GenCheckResultDto> last = lastChecks(form, draft, run.blueprint());
                if (!last.isEmpty()) {
                    results = new ArrayList<>(results);
                    results.addAll(last);
                    round.put("lastChecksFailed", last.stream().filter(GenCheckResultDto::needsRegeneration).map(GenCheckResultDto::name).toList());
                }
            }
            gateRounds.add(round);
            double checkCost = spent(run, reviewCalls) - checkStart;
            List<GenCheckResultDto> all = new ArrayList<>(results);
            gates.forEach(g -> all.add(g.result()));
            attemptLog.add(GenReportService.attemptLog(attempts, attemptStarted[0], all));
            List<GenCheckResultDto> failed = all.stream().filter(GenCheckResultDto::needsRegeneration).toList();
            if (failed.isEmpty() || gateSkipped) break;

            // 답 노출 품질 게이트가 설계도 사실이 아닌 문장만 지적하면 단계를 다시 만들지 않고 그 문장만 고친 뒤 검사와 품질 게이트를 다시 돈다(한 번. 또 걸리면 아래 다시 만들기)
            if (staged && !sentenceFixTried) {
                sentenceFixTried = true;
                D fixed = null;
                try {
                    fixed = run.fixLeakSentences(failed);
                } catch (RuntimeException e) {
                    log.warn("답 노출 문장 고치기 실패(단계를 다시 만든다): {}", e.getMessage());
                }
                if (fixed != null) {
                    draft = fixed;
                    continue;
                }
            }

            // 다시 만들 방법: 실패를 낸 단계만, 설계도 문제거나 예산이 다했으면 설계도부터, 그것도 다했으면 저장
            boolean natural = staged && run.restartsFrom(failed);
            java.util.Set<String> kinds = staged ? run.kinds(failed) : java.util.Set.of("test");
            RegenBudgetService.Redo how = budget.decide(staged, natural, kinds);
            if (how == RegenBudgetService.Redo.STOP) break;
            // 날짜, 문서 구조, 필러 실패는 설계도를 다시 받아도 안 고쳐진다: 단계 다시 만들기 예산을 다 썼으면 설계도 재시작 대신 멈춘다
            boolean soft = staged && !devTrack() && RegenBudgetService.softOnly(failed); // 비개발만(개발은 다른 세션이 고치는 중)
            if (soft && how == RegenBudgetService.Redo.RESTART && !natural) {
                budget.noteRestartSkipped(failed);
                break;
            }
            boolean same = budget.sameFailureAgain(failed); // 남은 시도가 있을 때만 본다(남은 시도가 없으면 원래대로 끝난다)
            // 같은 이유로 2번 연속 실패해도 글 단계 문제면 바로 멈추지 않고 한 번 "올림": 설계도 사실을 부분 수정해 다시 돈다(예산 밖). 그래도 같으면 멈춘다.
            // 날짜, 문서 구조, 필러 실패는 올리지 않는다(설계도를 고쳐도 안 풀린다)
            boolean lifted = same && !soft && staged && kinds.equals(java.util.Set.of("text")) && budget.lift();
            if (same && !lifted) {
                budget.noteFalseAlarm(run.presentInText(StageRouteService.pointedSentences(failed))); // 지목한 문장이 글에 실제 있으면 검사 오탐 의심으로 남긴다
                break;
            }
            List<GenCheckResultDto> redoArg = failed;
            if (lifted) {
                redoArg = List.of(new GenCheckResultDto(TaskPipelineService.BLUEPRINT_CHECK, false, failed.stream().map(c -> "검사 '" + c.name() + "' 가 같은 이유로 되풀이해 실패했습니다("
                        + clip(c.detail()) + "). 글 단계만 다시 써서는 고쳐지지 않으니 지적된 문장을 설계도 사실, 근거 칸에서 찾아 글에 그대로 쓰기 쉬운 한 문장으로 고치세요(줄바꿈, 따옴표, 표 줄이 섞이지 않게)").collect(Collectors.joining(" / "))));
            } else if (how == RegenBudgetService.Redo.RESTART && staged && !natural) {
                redoArg = List.of(new GenCheckResultDto(RESTART_CHECK, false, failed.stream().map(c -> c.name() + ": " + c.detail()).collect(Collectors.joining(" / "))));
            }
            List<String> planned = staged ? run.plannedStages(redoArg) : List.of();
            if (budget.overCap(attempts, planned, run.usage(), createCost, checkCost, spent(run, reviewCalls), failed)) break;
            if (!lifted) budget.use(how, kinds); // 올림은 예산 밖
            double discardedUsd = spent(run, reviewCalls) - attemptSpent[0];
            long discardedStarted = attemptStarted[0];
            attemptStarted[0] = System.nanoTime();
            attemptSpent[0] = spent(run, reviewCalls);
            attemptNo.set(attempts + 1);
            redoKeys.set(planned.stream().map(GenStep::find).filter(java.util.Objects::nonNull).toList());
            try {
                List<GenCheckResultDto> redoFinal = redoArg;
                draft = withResume(run, () -> run.redo(redoFinal, onStep), onStep, budget, outputLimitLog);
            } catch (RuntimeException e) {
                // 다시 만들기가 실패해도 이미 만든 결과는 버리지 않고 실패 표시와 함께 저장한다
                retryError = String.valueOf(e.getMessage());
                attemptLog.add(new AttemptLog(attempts + 1, false, Math.round((System.nanoTime() - attemptStarted[0]) / 1e9),
                        List.of(new Problem("다시 생성 실패", GenCheckResultDto.FAIL, String.valueOf(e.getMessage())))));
                break;
            }
            attempts++;
            sentenceFixTried = false;
            regenerations.add(discarded(regenerations.size() + 1, how == RegenBudgetService.Redo.RESTART || lifted ? "blueprint" : "stages", run.redone(),
                    failed.stream().map(c -> Map.<String, Object>of("name", c.name(), "detail", clip(c.detail()))).toList(), discardedStarted, discardedUsd));
        }

        // 마지막 실패 직전 마무리 수정(비개발, 켜 둔 때만): 이대로 저장하면 검사 실패본이 되는 과제에서, 남은 fail 이 모두 고칠 수 있는 코드 검사일 때만 과제 수정 에이전트를 한 번 부른다.
        // 고친 글이 코드 검사를 모두 통과하고 사실(숫자, 날짜, 이름, 소제목)이 그대로일 때만 고친 본을 쓰고, 아니면 원래 실패본을 그대로 저장한다. AI 검사는 다시 돌리지 않는다
        boolean finalFixed = false;
        if (staged && !devTrack() && genFix != null && genFix.finalFixOn() && !budget.capStopped() && !gateSkipped) {
            List<GenCheckResultDto> all = new ArrayList<>(results);
            gates.forEach(g -> all.add(g.result()));
            List<GenCheckResultDto> fails = all.stream().filter(GenCheckResultDto::needsRegeneration).toList();
            if (!fails.isEmpty() && genFix.eligible(fails)) {
                onStep.accept(GenStepDto.of(GenStep.FINAL_FIX, STEP_FINAL_FIXING));
                GenFixOutcomeDto<D> fix = run.finalFix(draft, fails, genFix);
                if (fix != null) {
                    Map<String, Object> rec = new LinkedHashMap<>(fix.record());
                    if (job != null) job.addCost(fix.costUsd());
                    if (fix.draft() != null) {
                        List<GenCheckResultDto> after = runChecks(form, fix.draft(), run);
                        List<String> still = after.stream().filter(GenCheckResultDto::needsRegeneration).map(GenCheckResultDto::name).toList();
                        rec.put("outcome", still.isEmpty() ? "saved" : "reverted");
                        if (!still.isEmpty()) rec.put("stillFailing", still);
                        if (still.isEmpty()) {
                            // 고친 글에 답이 새지 않았는지 답 노출 게이트 한 번만 다시 본다(비용을 아끼려 첫 게이트만). 못 돌렸거나 걸리면 원래 실패본을 저장한다
                            String leak = leakAfterFix(reviewer, form, run.blueprint(), fix.draft());
                            if (leak == null) {
                                draft = fix.draft();
                                results = after;
                                finalFixed = true;
                            } else {
                                rec.put("outcome", "reverted");
                                rec.put("leakRecheck", leak);
                            }
                        }
                    }
                    finalFixLog.add(rec);
                }
            }
        }

        // 설계도 부분 수정을 한 번 쓴 뒤에도 필요한 자료만으로 함정이 풀리면 실패가 아니라 경고로 남긴다(BizSoloSolveService.trapDodged)
        List<GenCheckResultDto> finalChecks = new ArrayList<>(results.stream().map(c -> !c.ok() && (BizSoloSolveService.TRAP_DODGED_NAME.equals(c.name()) || SoloSolveService.COMMON_ATTACH_NAME.equals(c.name()))
                ? new GenCheckResultDto(c.name(), false, "참고(설계도 부분 수정 뒤에도 남음): " + c.detail(), GenCheckResultDto.WARN) : c).toList());
        gates.forEach(g -> finalChecks.add(g.result()));
        if (finalFixed) finalChecks.add(new GenCheckResultDto(FINAL_FIX_UNVERIFIED, false, "글을 마무리 수정한 뒤 답 노출 게이트 하나만 다시 돌렸고, 나머지 품질 게이트와 AI 단독 풀이는 다시 돌리지 않았습니다. 검수에서 문서 간 모순을 직접 확인하세요", GenCheckResultDto.WARN));
        if (budget.capStopped()) finalChecks.add(new GenCheckResultDto(COST_CAP_CHECK, false, budget.capDetail()));
        if (budget.sameFailDetail() != null) finalChecks.add(new GenCheckResultDto(SAME_FAIL_CHECK, false, budget.sameFailDetail()));
        if (gateSkipped) finalChecks.add(GenCheckResultDto.unverified(GATE_SKIPPED, "품질 게이트 검사를 하지 못해 통과로 보지 않습니다(" + retryError + ")"));
        Map<String, Object> warnLog = new LinkedHashMap<>();
        if (gated && !gateSkipped && allPassed(finalChecks)) warnLog = addWarnings(reviewer, form, run, draft, gates, finalChecks);
        // 번역(afterChecks) 예산 = 생성 상한에서 남은 돈 + 번역 전용 추가 예산(통과한 과제를 번역 비용 때문에 버리지 않도록). AI 단독 풀이는 luna 라 몇 센트 미만이어서 빼지 않았다
        double translationBudget = Math.max(0, budget.cap() - spent(run, reviewCalls)) + props.translationAllowance(form.minutes());
        LATER_BUDGET.set(new LanguageVariantService.Budget(translationBudget, u -> StageCallService.cost(props, u)));
        Extra extra = afterChecks(form, draft, finalChecks, onStep);
        finalChecks.addAll(extra.checks());
        failIfCreditShort(finalChecks);
        results = finalChecks;

        List<StageUsageDto> usage = new ArrayList<>(run.usage());
        usage.addAll(reviewCalls.usage());
        usage.addAll(EXTRA_USAGE.get());
        Map<String, Object> detail = GenReportService.details(new GenReportService.Input(props, staged, details(draft), extra, usage, RUN_TALLY.get(), results,
                attempts, budget.cap(), budget.capStopped(), budget.costEstimates(), gateRounds, regenerations, budget.budgetRecord(), warnLog, outputLimitLog,
                run.blueprintRetries(), run.blueprintFixes(), run.redone(), budget.capBasis()));
        if (!finalFixLog.isEmpty()) detail.put("finalFix", finalFixLog);
        long in = usage.stream().mapToLong(StageUsageDto::inputTokens).sum();
        long out = usage.stream().mapToLong(StageUsageDto::outputTokens).sum();

        boolean passed = results.stream().noneMatch(c -> c.needsRegeneration() || c.unverified());
        if (job != null && !job.mayStore()) {
            throw new com.pair.domain.taskgen.exception.JobLostException("작업이 다른 워커에게 넘어갔거나 이미 과제가 저장되어 저장하지 않습니다: " + job.jobId());
        }
        if (!storable(results)) return new Outcome(null, false, attempts, results); // 저장하지 않는 실패: 과제 code 가 없다
        onStep.accept(GenStepDto.of(GenStep.SAVE, STEP_SAVING));
        long seconds = Math.round((System.nanoTime() - started) / 1e9);
        // 요청에 역량이 있으면 그대로, 비어 있으면 모델이 정한 값(검증해서 잘못된 key 는 버림)을 쓴다. 보고서 form 에도 이 값이 남는다
        TaskGenRequest saved = form.competencies() != null && !form.competencies().isEmpty() ? form
                : form.withCompetencies(TaskGenRequest.pickCompetencies(draftCompetencies(draft)));
        String code = save(saved, draft, new GenReport(GenReportService.models(usage, props.model()), attempts, seconds, in, out, passed, saved, results, retryError, detail, attemptLog), adminId, extra.files());
        return new Outcome(code, passed, attempts, results);
    }

    /** 품질 게이트의 경고와 일관성(C)·품질(Q) 점검 경고를 경고 검사로 덧붙이고, report 에 남길 요약을 돌려준다 */
    private Map<String, Object> addWarnings(TaskReviewService reviewer, TaskGenRequest form, TaskPipelineService.Run<D> run, D draft, List<GateRun> gates,
            List<GenCheckResultDto> finalChecks) {
        Map<String, Object> warnLog = new LinkedHashMap<>();
        List<Violation> warnings = new ArrayList<>();
        gates.forEach(g -> warnings.addAll(g.warnings()));
        warnings.addAll(consistencyWarnings(reviewer, form, run.blueprint(), draft, warnLog));
        for (var v : warnings) {
            finalChecks.add(new GenCheckResultDto(WARN_CHECK, false, v.item() + " " + v.location() + ": " + clip(v.quote()) + " → " + v.fix(), GenCheckResultDto.WARN));
        }
        warnLog.put("count", warnings.size());
        return warnLog;
    }

    /**
     * 일관성 검수 경고. pair.taskgen.review.consistency: classic(자료 전체를 한 번에 묻기, 기본), shadow(classic 결과를 쓰고 에이전트도 돌려 report 에만 기록),
     * agent(에이전트 결과를 쓴다. 실패나 예산 초과는 경고 하나)
     */
    private List<Violation> consistencyWarnings(TaskReviewService reviewer, TaskGenRequest form, BlueprintDto bp, D draft, Map<String, Object> warnLog) {
        String mode = consistencyAgent == null ? TaskReviewProperties.CLASSIC : consistencyAgent.mode(devTrack());
        if (TaskReviewProperties.GATE.equals(mode)) return List.of(); // 품질 게이트에서 이미 봤다(classic 호출은 중복이라 끈다)
        com.pair.domain.agent.dto.ReviewMaterialDto material = TaskReviewProperties.CLASSIC.equals(mode) ? null : reviewMaterial(bp, draft);
        if (material == null) mode = TaskReviewProperties.CLASSIC;
        List<Violation> classic = List.of();
        if (!TaskReviewProperties.AGENT.equals(mode)) {
            try {
                String input = checkInput(TaskReviewService.Check.CONSISTENCY, form, bp, draft);
                if (input != null) classic = TaskReviewService.withoutFlawEvidence(reviewer.run(TaskReviewService.Check.CONSISTENCY, Stage.REVIEW, input).violations(), bp);
            } catch (RuntimeException e) {
                warnLog.put("consistencyError", String.valueOf(e.getMessage()));
            }
        }
        List<Violation> spelling = classic.stream().filter(Violation::isSpelling).toList();
        if (!spelling.isEmpty()) {
            warnLog.put("spelling", spelling.stream().map(v -> v.location() + ": " + clip(v.quote())).toList());
            classic = classic.stream().filter(v -> !v.isSpelling()).toList();
        }
        if (TaskReviewProperties.CLASSIC.equals(mode)) return withSpelling(classic, spelling);
        ConsistencyAgentService.Result r = consistencyAgent.run(devTrack(), bp, material);
        StageUsageDto usage = new StageUsageDto("REVIEW:CONSISTENCY_AGENT", r.model(), r.effort(), r.inputTokens(), r.outputTokens(), r.millis() / 1000);
        recordUsage(usage);
        Map<String, Object> log = new LinkedHashMap<>();
        log.put("mode", mode);
        log.put("model", r.model());
        log.put("costUsd", StageCallService.cost(props, usage));
        log.put("classicFound", classic.stream().map(v -> v.item() + " " + v.location() + ": " + clip(v.quote())).toList());
        log.put("decided", r.decided());
        log.put("reason", r.reason());
        log.put("found", r.violations().stream().map(v -> v.item() + " " + v.location() + ": " + clip(v.quote())).toList());
        log.put("dropped", r.dropped());
        log.put("steps", r.steps());
        log.put("toolCalls", r.toolCalls());
        log.put("inputTokens", r.inputTokens());
        log.put("outputTokens", r.outputTokens());
        log.put("runId", r.runId());
        warnLog.put("consistencyAgent", log);
        if (TaskReviewProperties.SHADOW.equals(mode)) return withSpelling(classic, spelling);
        if (r.decided()) return withSpelling(r.violations(), spelling);
        return withSpelling(List.of(new Violation("Q0", "", "일관성 에이전트", "판정하지 못했습니다(" + clip(r.reason()) + ")")), spelling);
    }

    /** 일관성 지적 뒤에 맞춤법 경고(S1)를 이어 붙인다. 경고로만 남고 일관성 지적 수에는 들어가지 않는다 */
    private static List<Violation> withSpelling(List<Violation> consistency, List<Violation> spelling) {
        if (spelling.isEmpty()) return consistency;
        List<Violation> all = new ArrayList<>(consistency);
        all.addAll(spelling);
        return all;
    }

    /** 지금까지 쓴 비용($): 단계 호출 + 품질 게이트 호출 + 검사 안의 풀이 호출 */
    private double spent(TaskPipelineService.Run<D> run, StageCallService reviewCalls) {
        return StageCallService.cost(props, run.usage()) + reviewCalls.cost() + StageCallService.cost(props, EXTRA_USAGE.get());
    }

    /**
     * action 을 돌리다 생성 단계가 출력 한도에서 끊기면(StageOutputLimitException) 그 단계부터 이어 만든다. 예산은 단계 다시 만들기와 같다(RegenBudgetService).
     * 예산이 없으면 그대로 던진다
     */
    private D withResume(TaskPipelineService.Run<D> run, java.util.function.Supplier<D> action, Consumer<GenStepDto> onStep, RegenBudgetService budget, List<Map<String, Object>> log) {
        while (true) {
            try {
                return action.get();
            } catch (com.pair.domain.taskgen.exception.StageOutputLimitException e) {
                Stage stage = Stage.valueOf(e.stage());
                boolean resume = budget.canResume(stage);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("stage", e.stage());
                m.put("detail", clip(e.getMessage()));
                m.put("resumed", resume);
                log.add(m);
                if (!resume) throw e;
                budget.useResume(stage);
                action = () -> run.resumeFrom(stage, onStep);
            }
        }
    }

    /** report regenerations 한 항목: 다시 만들기 방법, 다시 돌린 단계, 원인, 이번에 버린 시도가 쓴 초(seconds)와 비용(costUsd) */
    private static Map<String, Object> discarded(int n, String kind, List<String> stages, List<Map<String, Object>> because, long startedNanos, double usd) {
        Map<String, Object> regen = new LinkedHashMap<>();
        regen.put("n", n);
        regen.put("kind", kind);
        regen.put("stages", stages);
        regen.put("because", because);
        regen.put("seconds", Math.round((System.nanoTime() - startedNanos) / 1e9));
        regen.put("costUsd", GenReportService.round4(usd));
        return regen;
    }

    static String clip(String s) {
        return s == null ? "" : s.length() > 80 ? s.substring(0, 80) + "…" : s;
    }

    /** lastChecks 안에서 AI 단독 풀이를 하면 true(진행 알림에 SOLO 를 먼저 알린다) */
    protected boolean soloInChecks() {
        return false;
    }

    /** 코드 검사와 AI 품질 게이트를 모두 통과한 시도에서만 도는 비싼 검사(BIZ: 다른 회사 모델이 풀기). 기본은 없음 */
    protected List<GenCheckResultDto> lastChecks(TaskGenRequest form, D draft, BlueprintDto bp) {
        return List.of();
    }

    /** 실행·계산 검사(+ run 이 있으면 단계 결과를 코드가 확인한 검사). 고친 Draft 는 run 의 단계 상태와 달라 run 검사는 건너뛴다 */
    private List<GenCheckResultDto> runChecks(TaskGenRequest form, D draft, TaskPipelineService.Run<D> run) {
        List<GenCheckResultDto> results = new java.util.ArrayList<>(runChecks(form, draft));
        if (run != null) results.addAll(run.checks());
        return results;
    }

    private List<GenCheckResultDto> runChecks(TaskGenRequest form, D draft) {
        return checks(form, draft).stream().map(c -> {
            try {
                return c.run(draft);
            } catch (RuntimeException e) {
                return new GenCheckResultDto(c.name(), false, "검사 중 오류: " + e.getMessage(), c.level());
            }
        }).toList();
    }
}
