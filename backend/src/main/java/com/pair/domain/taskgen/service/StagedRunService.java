package com.pair.domain.taskgen.service;

import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.BlueprintPatchDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.dto.StageUsageDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.service.TaskPipelineService.Run;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * 단계별 생성(BIZ·DEV)이 같이 쓰는 Run 뼈대: 다시 만들기 계획(어느 단계부터), 이어 만들기, 설계도 형식 검사 재시도, 조기 점검.
 * 단계 호출 자체(글·코드·문항·정답)와 단계 순서(execute)는 BizPipelineService·DevPipelineService 의 Run 이 맡는다.
 * 스프링 빈이 아니다(Run 마다 새로 만든다)
 */
abstract class StagedRunService<D> implements Run<D> {

    final TaskGenRequest form;
    final StageCallService calls;
    final boolean e6;
    final AiLimitsDto limits;
    BlueprintDto bp;
    List<GenCheckResultDto> checks = List.of();
    List<String> redone = List.of();
    final List<List<String>> blueprintRetries = new ArrayList<>();
    List<GenCheckResultDto> previous = List.of();
    /** 기계적 수정·부분 수정 기록(report blueprintFixes) */
    final List<String> blueprintFixes = new ArrayList<>();
    /** 마지막으로 받은(기계적 수정까지 한) 설계도 원본. 다시 만들기에서 부분 수정의 바탕 */
    private Object lastRaw;
    /** 다음 설계도 단계에서 처음부터 쓰지 않고 lastRaw 를 고칠 위반 목록(설계도 검사만 실패해 다시 만들 때). 없으면 null */
    private List<String> patchProblems;

    StagedRunService(TaskGenRequest form, StageCallService calls, boolean e6) {
        this.form = form;
        this.calls = calls;
        this.e6 = e6;
        this.limits = AiLimitsDto.forMinutes(form.minutes());
    }

    /** 이 종류의 전체 단계(E6·M6 가 켜지면 FILLER 가 들어간다) */
    abstract Set<Stage> allStages();

    /** 실패한 검사 하나를 고칠 단계들 */
    abstract Function<GenCheckResultDto, Set<Stage>> owners();

    /** 정답 쪽 검사 뒤에 같이 다시 돌 단계 기본값(BIZ 는 WRITING, DEV 는 CODE) */
    abstract Stage answerFollows();

    /** 설계도 코드 검사 문제 목록 */
    abstract List<String> blueprintProblems(BlueprintDto b);

    /** 단계 순서대로 부른다. plan 이 null 이면 처음부터 */
    abstract D execute(StageRouteService.Plan plan, Consumer<GenStepDto> onStep);

    @Override
    public D create(Consumer<GenStepDto> onStep) {
        return execute(null, onStep);
    }

    private StageRouteService.Plan plan(List<GenCheckResultDto> failed) {
        return StageRouteService.plan(routed(failed), owners(), allStages(), EnumSet.of(answerFollows()));
    }

    private List<GenCheckResultDto> routed(List<GenCheckResultDto> failed) {
        return failed.stream().map(c -> StageRouteService.reroute(bp, c, previous)).toList();
    }

    @Override
    public Set<String> kinds(List<GenCheckResultDto> failed) {
        return StageRouteService.kinds(routed(failed), owners());
    }

    @Override
    public List<String> plannedStages(List<GenCheckResultDto> failed) {
        return plan(failed).stages().stream().map(Enum::name).toList();
    }

    @Override
    public boolean restartsFrom(List<GenCheckResultDto> failed) {
        return plan(failed).fromBlueprint();
    }

    @Override
    public D resumeFrom(Stage stage, Consumer<GenStepDto> onStep) {
        StageRouteService.Plan plan = StageRouteService.from(stage, allStages());
        redone = plan.stages().stream().map(Enum::name).toList();
        return execute(plan, onStep);
    }

    @Override
    public D redo(List<GenCheckResultDto> failed, Consumer<GenStepDto> onStep) {
        StageRouteService.Plan plan = plan(failed);
        redone = plan.stages().stream().map(Enum::name).toList();
        previous = failed;
        patchProblems = plan.fromBlueprint() && !failed.isEmpty() && failed.stream().allMatch(c -> c.name().equals(TaskPipelineService.BLUEPRINT_CHECK))
                ? failed.stream().flatMap(c -> java.util.Arrays.stream(String.valueOf(c.detail()).split(" / "))).toList() : null;
        return execute(plan, onStep);
    }

    /** 이번에 돌릴 단계들 */
    Set<Stage> stagesOf(StageRouteService.Plan plan) {
        return plan == null ? allStages() : plan.stages();
    }

    /** 설계도부터 다시 만드는가(처음이거나 설계도 문제): 그러면 단계마다 이전 피드백 없이 쓴다 */
    static boolean restarts(StageRouteService.Plan plan) {
        return plan == null || plan.fromBlueprint();
    }

    /**
     * 설계도를 받고 기계적 수정(fix) → 코드 검사 → (통과하면) 조기 점검 → 걸리면 최대 2번 고친다(고친 것도 검사한다).
     * 고칠 때는 설계도 전체를 다시 쓰지 않고 위반 항목만 고치는 부분 수정(BlueprintPatchService)을 먼저 부르고, 패치를 덮지 못하면 예전처럼 전체를 다시 받는다.
     * 재시도를 다 쓰고도 남은 문제는 blueprintRetries 의 마지막 항목으로 남는다.
     * fix: 직군별 기계적 규칙(개발 출력 비교형은 OutputBlueprintFixService, 없으면 UnaryOperator.identity())
     */
    <T> BlueprintDto blueprintWithRetries(String system, String user, Class<T> type, UnaryOperator<T> fix, Function<T, BlueprintDto> toBlueprint, boolean biz) {
        T raw = null;
        List<String> carried = patchProblems;
        patchProblems = null;
        if (carried != null && type.isInstance(lastRaw)) raw = patch(system, user, type, type.cast(lastRaw), carried); // 앞 시도의 설계도 검사 실패만 남았으면 고쳐 쓴다
        raw = fix.apply(raw != null ? raw : calls.call(Stage.BLUEPRINT, system, user, type));
        BlueprintDto b = BlueprintService.normalized(toBlueprint.apply(raw), biz);
        List<String> problems = blueprintProblems(b);
        if (problems.isEmpty()) problems = earlyReview(b);
        if (problems.isEmpty()) problems = blueprintOnlyProblems(b);
        // 설계도 형식 문제는 2번, 설계도만 보는 검사(경고 포함)에 걸린 것뿐이면 1번만 고쳐 본다
        for (int retry = 0; !problems.isEmpty() && retry < (blueprintProblems(b).isEmpty() ? 1 : 2); retry++) {
            blueprintRetries.add(List.copyOf(problems));
            T next = patch(system, user, type, raw, problems);
            if (next == null) next = calls.call(Stage.BLUEPRINT, system, user + "\n\n설계도가 아래 문제로 걸렸습니다. 고쳐서 다시 내세요:\n- " + String.join("\n- ", problems), type);
            raw = fix.apply(next);
            b = BlueprintService.normalized(toBlueprint.apply(raw), biz);
            problems = blueprintProblems(b);
            if (problems.isEmpty()) problems = blueprintOnlyProblems(b);
        }
        // 설계도만 보는 검사의 남은 문제는 그 검사의 최종 결과(경고 또는 실패)로 남으므로 설계도 형식 실패 기록에는 넣지 않는다
        if (!problems.isEmpty() && !blueprintProblems(b).isEmpty()) blueprintRetries.add(List.copyOf(problems));
        lastRaw = raw;
        return b;
    }

    /**
     * 설계도만 보고 알 수 있는 검사들(결함 근거 파일 수, 헷갈리는 자료 비율, 예시 모양 …). 글·코드를 쓰기 전에 설계도 부분 수정으로 싸게 고치려고 돌린다.
     * 결과는 최종 검사 기록에도 그대로 남으므로(등급 그대로) 여기서 못 고쳐도 설계도 형식 실패로 만들지 않는다. 기본은 없음
     */
    List<GenCheckResultDto> blueprintOnlyChecks(BlueprintDto b) {
        return List.of();
    }

    private List<String> blueprintOnlyProblems(BlueprintDto b) {
        return blueprintOnlyChecks(b).stream().filter(c -> !c.ok()).map(c -> c.name() + ": " + c.detail()).toList();
    }

    /** 부분 수정 호출 1번: 이전 설계도 + 위반 목록 → 바꿀 칸 목록을 받아 덮는다. 덮지 못하면 null(부르는 쪽이 전체를 다시 받는다) */
    private <T> T patch(String system, String user, Class<T> type, T previous, List<String> problems) {
        BlueprintPatchDto p = calls.call(Stage.BLUEPRINT, PATCH_LABEL, system, BlueprintPatchService.input(user, previous, problems), BlueprintPatchDto.class);
        T out = BlueprintPatchService.apply(previous, p, type);
        blueprintFixes.add(out == null ? "부분 수정을 덮지 못해 설계도 전체를 다시 받음" : "부분 수정으로 " + p.changes().size() + "칸 고침");
        return out;
    }

    /** 부분 수정 호출의 기록 이름(BLUEPRINT:PATCH) */
    static final String PATCH_LABEL = "PATCH";

    private List<String> earlyReview(BlueprintDto b) {
        try {
            return blueprintReview(b);
        } catch (RuntimeException e) {
            return List.of(); // 이 점검이 실패해도 과제를 버리지 않는다(관문이 다시 본다)
        }
    }

    /** 설계도 조기 점검(AI) 한 번. 출력 비교형은 공개 예시 계획을 함께 보는 점검으로 바꾼다 */
    List<String> blueprintReview(BlueprintDto b) {
        return new TaskReviewService(calls).blueprintProblems(b);
    }

    @Override
    public BlueprintDto blueprint() {
        return bp;
    }

    @Override
    public List<GenCheckResultDto> checks() {
        return checks;
    }

    @Override
    public List<StageUsageDto> usage() {
        return calls.usage();
    }

    @Override
    public List<String> redone() {
        return redone;
    }

    @Override
    public List<List<String>> blueprintRetries() {
        return List.copyOf(blueprintRetries);
    }

    @Override
    public List<String> blueprintFixes() {
        return List.copyOf(blueprintFixes);
    }
}
