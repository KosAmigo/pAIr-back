package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.BasisPickDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CaseInputDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.DevAnswerDto;
import com.pair.domain.taskgen.dto.DevCodeDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.DevOutputAnswerDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.FillerDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.dto.ReviewResultDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.entity.GenStep;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import com.pair.infra.sandbox.CodeRunner;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 출력 비교형 개발 과제의 단계별 생성(pAIr-docs 설계/출력_비교형_개발_과제.md, 과제_생성_파이프라인.md):
 * 설계도(명령 목록·사례 계획) → 글(입출력 형식·공개 예시는 코드가 붙임) → 시작 코드(클래스만, Main 은 코드가 만듦) → 정답 쪽(클래스만)
 * → 사례(모델은 입력만, 기대 출력은 Java 정답 + 생성 Main 을 실행해서) → 관련 적은 자료. 스프링 빈이 아니다(Run 마다 새로 만든다)
 */
final class DevOutputRunService extends StagedRunService<DevDraftDto> {

    private static final Set<Stage> ALL = EnumSet.of(Stage.BLUEPRINT, Stage.WRITING, Stage.CODE, Stage.ANSWER, Stage.CASES);
    private static final Set<Stage> ALL_E6 = EnumSet.of(Stage.BLUEPRINT, Stage.WRITING, Stage.CODE, Stage.ANSWER, Stage.CASES, Stage.FILLER);
    /** 실행 결과가 나쁜 사례만 다시 쓰는 횟수 */
    static final int CASE_REWRITES = 2;
    /** 사례 입력이 원인일 수 있어, 걸리면 사례 입력도 다시 쓰게 하는 검사(오답과 결함을 숨은 사례가 못 가름) */
    private static final Set<String> CASE_CAUSED = Set.of(OutputCheckService.START_FLAW, OutputCheckService.WRONG, OutputCheckService.FLAW_CASES);

    private final CodeRunner runner;
    private final OutputMainService mains;
    /** 이 과제의 업무 자료 형태 2~3가지(코드가 고른다). 설계도·작성 입력에 붙고 설계도 검사가 지켰는지 본다 */
    private final List<String> artifactKinds = ArtifactService.pickKinds(JobCallService.promptRandom());
    /** 업무 자료 파일 이름과 날짜(코드가 과제마다 다르게 정한다) */
    private final ArtifactService.Names artifactNames = ArtifactService.pickNames(artifactKinds, JobCallService.promptRandom());

    private DevOutputBlueprintDto plan;
    /** 번호 이름 → 설계도에서 모델이 지은 이름 */
    private Map<String, String> planNames = Map.of();
    private DevWritingDto writing;
    private DevCodeDto code;
    private DevOutputAnswerDto answer;
    private FillerDto filler;
    private List<OutputCaseDto> cases;
    private List<GenCheckResultDto> caseChecks = List.of();
    /** 근거 고르기가 찾은 "한도와 같은 값, 0 값인데 근거가 결과를 말하지 않는" 필수 사례 점검 결과(없으면 null) */
    private GenCheckResultDto edgeLeft;
    /** 앞 시도에서 경계 변형이 필수 사례를 모두 통과해 요구한 경계 안내(다음 시도의 사례 쓰기가 이어받는다) */
    private String boundaryCarry = "";
    /** 정답 쪽 호출이 준 "판단:" 풀이(판단 지점의 다른 선택). 사례 단계가 돌려 보고 저장하는 altSolutions 에는 넣지 않는다 */
    private List<DevDraftDto.AltSolution> judgmentAlts = List.of();

    DevOutputRunService(TaskGenRequest form, StageCallService calls, boolean e6, CodeRunner runner, OutputMainService mains) {
        super(form, calls, e6);
        this.runner = runner;
        this.mains = mains;
    }

    @Override
    Set<Stage> allStages() {
        return e6 ? ALL_E6 : ALL;
    }

    @Override
    Function<GenCheckResultDto, Set<Stage>> owners() {
        List<String> fillers = FillerService.devFiles(filler).stream().map(FileDraft::path).toList();
        return c -> owners(c, fillers);
    }

    /** 출력 비교형 검사 → 다시 돌릴 단계. 모르는 이름은 테스트형 규칙(DevPipelineService.owners)을 따른다 */
    static Set<Stage> owners(GenCheckResultDto c, List<String> fillers) {
        if (fillerCompileFailure(c, fillers)) return EnumSet.of(Stage.FILLER);
        Set<Stage> s = EnumSet.noneOf(Stage.class);
        s.addAll(switch (c.name()) {
            case OutputCaseService.CASE_INPUT_CHECK, OutputQualityService.CASE_OVERLAP, OutputQualityService.ID_CASE_CHECK, BoundaryMutantService.CHECK,
                    OutputBasisService.EDGE_CHECK, JudgmentAltService.CHECK -> EnumSet.of(Stage.CASES);
            case OutputQualityService.ID_TEXT_CHECK, OutputQualityService.DEMO_CHECK -> EnumSet.of(Stage.WRITING);
            case AnswerScopeService.CHECK, OutputCaseService.ANSWER_RUN_CHECK, OutputCaseService.REPRO_CHECK, OutputCaseService.ORDER_CHECK -> EnumSet.of(Stage.ANSWER);
            case OutputCaseService.START_COMPILE_CHECK -> EnumSet.of(Stage.CODE);
            case OutputCheckService.FAKE -> EnumSet.of(Stage.BLUEPRINT);
            case FillerService.SIZE_CHECK -> EnumSet.of(Stage.FILLER);
            default -> OutputCheckService.CODE_OWNED.contains(c.name()) ? EnumSet.of(Stage.CODE)
                    : OutputCheckService.ANSWER_OWNED.contains(c.name()) ? EnumSet.of(Stage.ANSWER)
                    : DevPipelineService.owners(c, fillers);
        });
        // 기대 출력은 시작 코드·정답에서 나오므로 둘 중 하나를 다시 만들면 사례 단계(기대 출력 다시 만들기)도 계획에 넣는다(진행 표시가 실제와 같게)
        if (s.contains(Stage.CODE) || s.contains(Stage.ANSWER)) s.add(Stage.CASES);
        return s;
    }

    /**
     * 시작 코드, 정답, 오답, 다른 풀이를 돌리는 검사가 컴파일 오류로 실패했고 그 오류가 필러 파일을 가리키면 범인은 필러다.
     * 시작 코드와 정답을 다시 써도 같은 필러가 남아 같은 실패가 되풀이되므로 필러 단계로 보낸다
     */
    private static boolean fillerCompileFailure(GenCheckResultDto c, List<String> fillers) {
        String d = c.detail();
        if (d == null || !d.contains("컴파일되지") || fillers.stream().noneMatch(d::contains)) return false;
        return OutputCheckService.CODE_OWNED.contains(c.name()) || OutputCheckService.ANSWER_OWNED.contains(c.name()) || OutputCaseService.START_COMPILE_CHECK.equals(c.name());
    }

    @Override
    Stage answerFollows() {
        return Stage.CODE;
    }

    @Override
    DevDraftDto execute(StageRouteService.Plan p, Consumer<GenStepDto> onStep) {
        Set<Stage> st = stagesOf(p);
        boolean restart = restarts(p);
        if (st.contains(Stage.BLUEPRINT)) {
            onStep.accept(GenStepDto.of(GenStep.BLUEPRINT, TaskPipelineService.STEP_BLUEPRINT));
            DevOutputBlueprintDto before = plan;
            bp = blueprint(p == null ? "" : StageRouteService.feedback(p.all()));
            if (p != null && StageRouteService.textCellsOnly(before, plan)) {
                // 부분 수정이 사실, 판단, 사례 근거 문장만 바꿨다: 시작 코드와 정답은 그대로 맞으니 작성과 사례만 다시 돌고 필러는 검사만 다시 본다
                st = EnumSet.copyOf(StageRouteService.TEXT_CELL_STAGES);
                redone = st.stream().map(Enum::name).toList();
                blueprintFixes.add("설계도 사실, 판단, 사례 근거 문장만 바뀌어 작성과 사례만 다시 돌림(시작 코드, 정답, 필러는 그대로)");
            } else {
                filler = null; // 설계도가 바뀌었으니 앞 시도의 필러는 낡았다(근거 점검에 걸려 필러를 건너뛰어도 낡은 필러가 저장되거나 총량 검사에 쓰이지 않게)
            }
        }
        if (st.contains(Stage.WRITING)) {
            onStep.accept(GenStepDto.of(GenStep.WRITING, TaskPipelineService.STEP_WRITING));
            List<GenCheckResultDto> writingFailed = restart ? List.of() : p.byStage().getOrDefault(Stage.WRITING, List.of());
            writing = write(restart ? "" : TaskWritingService.writerFeedback(writingFailed, modelText()) + qualityDetails(writingFailed));
            earlyWritingGate();
        }
        if (st.contains(Stage.CODE)) {
            onStep.accept(GenStepDto.of(GenStep.CODE, TaskPipelineService.STEP_CODE));
            code = writeCompilableCode(restart ? "" : StageRouteService.feedback(p.byStage().get(Stage.CODE)));
            sizeRewrites = 0; // 필요한 클래스 크기가 바뀌었으니 이전 필러 다시 쓰기는 새 크기에 맞춘 것이 아니다
        }
        if (st.contains(Stage.ANSWER)) {
            onStep.accept(GenStepDto.of(GenStep.ANSWER, TaskPipelineService.STEP_ANSWER));
            answer = answer(restart ? "" : StageRouteService.feedback(p.byStage().get(Stage.ANSWER)));
        }
        // 기대 출력은 정답·시작 코드·명령 목록에 달려 있어 그중 하나라도 다시 만들면 사례 단계도 다시 돈다(입력은 설계도·사례 단계가 다시 돌 때만 새로 쓴다)
        if (st.contains(Stage.BLUEPRINT) || st.contains(Stage.CODE) || st.contains(Stage.ANSWER)) boundaryCarry = ""; // 변형은 정답과 시작 코드에서 나오므로 이들이 바뀌면 앞의 안내는 낡았다
        boolean casesRan = st.contains(Stage.CASES) || st.contains(Stage.CODE) || st.contains(Stage.ANSWER) || cases == null;
        if (casesRan) {
            onStep.accept(GenStepDto.of(GenStep.CASES, TaskPipelineService.STEP_CASES));
            List<GenCheckResultDto> inputFailed = p == null ? List.of() : p.byStage().getOrDefault(Stage.CASES, List.of()).stream()
                    .filter(c -> c.name().equals(OutputCaseService.CASE_INPUT_CHECK) || c.name().equals(OutputQualityService.CASE_OVERLAP)
                            || c.name().equals(OutputQualityService.ID_CASE_CHECK) || c.name().equals(BoundaryMutantService.CHECK)
                            || c.name().equals(OutputBasisService.EDGE_CHECK) || c.name().equals(JudgmentAltService.CHECK) || c.name().equals(TaskPipelineService.BACKING_GATE)).toList();
            boolean onlyCases = st.contains(Stage.CASES) && !st.contains(Stage.CODE) && !st.contains(Stage.ANSWER); // 사례 단계부터 이어 만들기 등
            // 사례가 오답이나 결함을 못 가려 탈락했는데 CODE, ANSWER 만 다시 쓰면 같은 사례 입력을 다시 써서 같은 이유로 또 탈락한다(10차 검토 food 2차, 4차).
            // 그 검사가 걸렸으면 사례 입력도 그 이유를 알려 다시 쓴다(피드백이 달라 호출 캐시도 쓰지 않는다)
            List<GenCheckResultDto> caseCaused = p == null ? List.of() : p.all().stream().filter(c -> CASE_CAUSED.contains(c.name())).toList();
            boolean rewrite = cases == null || st.contains(Stage.BLUEPRINT) || !inputFailed.isEmpty() || onlyCases || !caseCaused.isEmpty();
            List<GenCheckResultDto> why = new ArrayList<>(inputFailed);
            why.addAll(caseCaused);
            cases(rewrite, restart || why.isEmpty() ? "" : StageRouteService.feedback(why));
        }
        // 근거와 사례 판별 점검(테스트 근거 품질 게이트)를 관련 적은 자료를 쓰기 전에 돌린다: 걸리면 그 비싼 단계와 뒤의 품질 게이트 검사를 하지 않고 바로 다시 만든다
        tidyText();
        if (casesRan || st.contains(Stage.WRITING) || st.contains(Stage.BLUEPRINT)) earlyBackingReview();
        // 사례 검사가 이미 실패했으면 이 시도는 어차피 다시 만들어지므로 비싼 필러 단계를 건너뛴다(11차 검토 workshop: 필러 5호출 약 1시간)
        boolean backingFailed = earlyBacking.stream().anyMatch(GenCheckResultDto::needsRegeneration) || caseChecks.stream().anyMatch(GenCheckResultDto::needsRegeneration);
        if (e6 && !backingFailed && (st.contains(Stage.FILLER) || filler == null)) { // filler == null: 앞에서 근거 점검에 걸려 건너뛴 경우
            onStep.accept(GenStepDto.of(GenStep.FILLER, TaskPipelineService.STEP_FILLER));
            filler = fill(restart ? "" : fillerFeedback(p));
        }
        return build();
    }

    private DevDraftDto build() {
        DevDraftDto draft = assemble(filler);
        List<GenCheckResultDto> out = new ArrayList<>(preChecks(draft));
        out.addAll(caseChecks);
        out.addAll(earlyBacking);
        checks = out;
        return draft;
    }

    /** 사례 단계 직후의 테스트 근거 점검 결과(통과 한 줄과 경고들, 실패 한 줄). 점검을 못 했으면 비어 있다 */
    private List<GenCheckResultDto> earlyBacking = List.of();
    /** earlyBacking 이 통과했다: 마지막 품질 게이트 단계에서 같은 점검을 다시 하지 않는다 */
    private boolean backingChecked;

    @Override
    public boolean backingChecked() {
        return backingChecked;
    }

    /**
     * 근거 문장이 사례의 기대 결과를 정하는지(정답 규칙과 그럴듯한 오답 규칙을 가르는지) 모델이 보는 점검(REVIEW/BACKING)을 사례 단계 직후에 한 번 돈다.
     * 예전에는 관련 적은 자료와 답 노출 품질 게이트 뒤에서야 돌아, 설계도가 원인인 실패가 이미 만든 글, 정답, 사례, 자료를 모두 버리게 했다(7차 검토 carrier 시도 1).
     * 점검 호출이 실패하면 결과 없이 두고 마지막 품질 게이트가 다시 본다
     */
    private void earlyBackingReview() {
        backingChecked = false;
        earlyBacking = List.of();
        try {
            String input = TaskReviewService.devInput(TaskReviewService.Check.BACKING, form, bp, assemble(null));
            if (input == null) return;
            var found = new TaskReviewService(calls).run(TaskReviewService.Check.BACKING, Stage.REVIEW, input);
            BackingFilter filtered = filterBacking(found.violations(), this::startDiffersOnCase, this::altDiffersOnCase);
            List<GenCheckResultDto> out = new ArrayList<>();
            GenCheckResultDto gate = TaskReviewService.result(TaskReviewService.BACKING_GATE, filtered.kept());
            out.add(gate);
            filtered.kept().stream().filter(v -> !v.mustFix()).forEach(v -> out.add(new GenCheckResultDto(TaskGeneratorService.WARN_CHECK, false,
                    v.item() + " " + v.location() + ": " + TaskGeneratorService.clip(v.quote()) + " → " + v.fix(), GenCheckResultDto.WARN)));
            filtered.softened().forEach(v -> out.add(new GenCheckResultDto(TaskGeneratorService.WARN_CHECK, false,
                    "optional 사례 근거 지적(경고로 낮춤) " + v.item() + " " + v.location() + ": " + TaskGeneratorService.clip(v.quote()) + " → " + v.fix(), GenCheckResultDto.WARN)));
            filtered.dropped().forEach(v -> blueprintFixes.add("근거 점검의 \"두 규칙이 같다\" 주장을 시작 코드 실행으로 확인해 버림(시작 코드 출력이 정답과 다름): " + v.location()));
            earlyBacking = out;
            backingChecked = gate.ok();
        } catch (RuntimeException e) {
            blueprintFixes.add("사례 단계 직후 테스트 근거 점검 호출 실패(마지막 품질 게이트가 다시 본다): " + e.getMessage());
        }
    }

    /** 근거 점검 위반을 거른 결과: 남길 것, optional 사례라 경고로 낮출 것, 주장이 틀려 버린 것 */
    record BackingFilter(List<ReviewResultDto.Violation> kept, List<ReviewResultDto.Violation> softened, List<ReviewResultDto.Violation> dropped) {}

    private static final Pattern CASE_IN_LOCATION = Pattern.compile("(required|optional|sample)_\\d+");
    /** "두 규칙의 결과가 같아 사례로 가를 수 없다" 꼴의 주장 */
    /** 두 규칙의 결과가 같다는 뜻이 분명한 말만(근거 문장을 바꿔야 하는 위반이라 사례 단계로 돌리지 않는다). "같은 날짜"처럼 낱말 하나는 아니다 */
    private static final Pattern SAME_RESULT = Pattern.compile("같은 값|같은 결과|결과가 같|값이 같|구별할 수 없|구분할 수 없|가를 수 없|가르지 못");
    private static final Pattern SAME_CLAIM =Pattern.compile("같(?:은|다|으므로|아|게|고)|구별|구분|가르지|가를 수 없|무관");

    /**
     * M2 위반 거르기(10차 검토 joint: 검수 모델의 계산 실수로 탈락, optional 사례의 엄격한 지적으로 탈락).
     * (1) optional 사례에 대한 지적은 실패가 아니라 경고로 낮춘다(응시자 필수 판정에 쓰이지 않음).
     * (2) 필수 사례에 대한 "두 규칙이 같은 값이라 못 가른다" 주장은, 시작 코드(결함 있는 규칙)가 그 사례 입력에서 정답과 다른 출력을 내면 코드로 틀렸음이 확인되므로 버린다.
     * 검수 모델이 고칠 단계(stage)를 정해 준 위반은 건드리지 않는다.
     * startDiffers: 사례 이름 → 시작 코드 출력이 정답(기대 출력)과 다른가
     */
    static BackingFilter filterBacking(List<ReviewResultDto.Violation> violations, java.util.function.Predicate<String> startDiffers) {
        return filterBacking(violations, startDiffers, name -> true);
    }

    /**
     * 13차 검토 shuttle, welfare: 사례 하나가 문제인 hiddenCase 위반(근거가 값을 못 가른다는 주장이 아님)은 설계도부터 전체를 다시 돌리지 않고 사례 단계(CASES)만 다시 돌린다.
     * 그리고 검수자의 다른 풀이를 그 사례로 실제 실행해 정답과 같은 출력이면 오탐이라 버린다.
     * altDiffers: 사례 이름 → 검수자의 다른 풀이 출력이 정답과 다른가(확인할 수 없으면 true: 위반을 남긴다)
     */
    static BackingFilter filterBacking(List<ReviewResultDto.Violation> violations, java.util.function.Predicate<String> startDiffers,
            java.util.function.Predicate<String> altDiffers) {
        List<ReviewResultDto.Violation> kept = new ArrayList<>(), softened = new ArrayList<>(), dropped = new ArrayList<>();
        for (var v : nz(violations)) {
            Matcher m = CASE_IN_LOCATION.matcher(v.location() == null ? "" : v.location());
            String claimText = (v.quote() == null ? "" : v.quote()) + " " + (v.fix() == null ? "" : v.fix());
            boolean sameClaim = SAME_CLAIM.matcher(claimText).find();
            boolean sameResult = SAME_RESULT.matcher(claimText).find();
            if (!v.mustFix() || !m.find()) {
                kept.add(v);
            } else if ("optional".equals(m.group(1))) {
                softened.add(v);
            } else if ("required".equals(m.group(1)) && (v.stage() == null || v.stage().isBlank()) && sameClaim && startDiffers.test(m.group())) {
                dropped.add(v);
            } else if ("required".equals(m.group(1)) && v.location().contains("hiddenCase") && !sameResult && !altDiffers.test(m.group())) {
                dropped.add(v);
            } else if ("required".equals(m.group(1)) && v.location().contains("hiddenCase") && "BLUEPRINT".equalsIgnoreCase(Objects.requireNonNullElse(v.stage(), "").strip())) {
                // 근거가 사례를 못 가르는 것(두 규칙의 결과가 같음 포함)도 근거를 사례 단계 끝에서 다시 고르면 풀리므로 설계도부터 다시 돌지 않는다
                kept.add(new ReviewResultDto.Violation(v.item(), v.quote(), v.location(), v.fix(), "CASES"));
            } else {
                kept.add(v);
            }
        }
        return new BackingFilter(kept, softened, dropped);
    }

    private List<DevDraftDto.FileDraft> altFiles;

    /** 검수자의 다른 풀이를 이름의 사례로 돌려 정답과 다른 출력이 나오는가. 풀이를 못 받거나 컴파일·실행이 안 되면 확인할 수 없으니 true(위반을 남긴다) */
    private boolean altDiffersOnCase(String name) {
        try {
            DevDraftDto draft = assemble(null);
            if (altFiles == null) {
                String input = TaskReviewService.devInput(TaskReviewService.Check.ALT, form, bp, draft);
                altFiles = input == null ? List.of() : new TaskReviewService(calls).alternative(input);
            }
            List<DevDraftDto.FileDraft> classes = altFiles.stream().filter(f -> f != null && f.path() != null && f.content() != null && f.path().startsWith("src/")
                    && !com.pair.infra.sandbox.OutputCases.isFixed(f.path())).toList();
            if (classes.isEmpty()) return true;
            OutputRunService runs = new OutputRunService(runner, draft);
            OutputCaseService.Outputs r = runs.run(classes);
            return !r.compiled() || runs.mismatches(r).containsKey(name);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** 이름의 필수 사례를 시작 코드로 돌린 출력이 정답으로 만든 기대 출력과 다른가(돌릴 수 없으면 false) */
    private boolean startDiffersOnCase(String name) {
        OutputCaseDto c = nz(cases).stream().filter(x -> name.equals(x.name())).findFirst().orElse(null);
        if (c == null || c.input() == null || c.expected() == null) return false;
        OutputCaseService.Outputs r = OutputCaseService.run(runner, code.files(), List.of(), mains.javaMain(commands()), List.of(c));
        return r.compiled() && r.outputs().containsKey(name) && !Objects.equals(r.outputs().get(name), OutputCaseService.normalize(c.expected()));
    }

    /** 답 노출 문장만 고침: 설명, 요구사항, NOTES, 후속 질문에서 문장을 바꾼다(입력 형식과 공개 예시는 조립 때 코드가 붙인다) */
    @Override
    DevDraftDto replaceSentences(Map<String, String> fixes) {
        DevWritingDto w = writing;
        DevWritingDto nw = new DevWritingDto(GateSentenceFixService.replacedAll(w.description(), fixes), GateSentenceFixService.replacedAll(w.requirements(), fixes),
                GateSentenceFixService.replaced(w.notes(), fixes), GateSentenceFixService.replaced(w.taskFollowUp(), fixes),
                w.artifactList().stream().map(a -> new DevWritingDto.Artifact(a.path(), GateSentenceFixService.replaced(a.content(), fixes))).toList(),
                w.ticket() == null ? null : new DevWritingDto.TicketDraft(GateSentenceFixService.replaced(w.ticket().title(), fixes), w.ticket().priority(), w.ticket().requester(),
                        w.ticket().acceptance() == null ? List.of() : w.ticket().acceptance().stream().map(a -> GateSentenceFixService.replaced(a, fixes)).toList(), w.ticket().links()));
        if (nw.equals(w)) return null;
        writing = nw;
        backingChecked = false; // 글이 바뀌었으니 마지막 품질 게이트가 테스트 근거 점검을 다시 본다
        earlyBacking = List.of();
        return build();
    }

    // ---- 1. 설계도 ----

    private BlueprintDto blueprint(String feedback) {
        String system = TaskPromptService.devOutputBlueprint(form.minutes(), TaskPromptService.outputDepth(form.minutes(), e6), e6);
        String user = "제한 시간: " + form.minutes() + "분\n주제: " + form.topic() + "\n함정: " + form.trap() + ArtifactService.blueprintLine(artifactKinds, artifactNames)
                + (feedback.isEmpty() ? "" : "\n\n" + feedback) + LanguageRuleService.blueprintLine();
        return blueprintWithRetries(system, user, DevOutputBlueprintDto.class, this::fixed, this::received, false);
    }

    /** 기계적 수정(사례 이름 번호, 핵심어, 명령 이름, javaImport). 모델이 지은 사례 이름은 planNames 에 기억해 숨김 _gen/ 에만 남긴다 */
    private DevOutputBlueprintDto fixed(DevOutputBlueprintDto o) {
        OutputBlueprintFixService.Fixed f = OutputBlueprintFixService.fix(OutputBlueprintFixService.renamedSequencedIds(o, blueprintFixes), form.minutes(), planNames, blueprintFixes);
        planNames = f.planNames();
        return f.blueprint();
    }

    /** 받은 설계도: 명령 목록의 빈 칸을 정리해 두고 공통 설계도로 바꾼다(재시도마다 마지막 것이 남는다) */
    private BlueprintDto received(DevOutputBlueprintDto o) {
        plan = new DevOutputBlueprintDto(o.title(), o.summary(), o.code(), o.category(), o.competencies(), o.scenario(), o.api(), o.facts(), o.flaws(),
                o.judgments(), o.trapKeywords(), OutputCaseService.normalized(o.commandList()), o.cases(), o.neededFiles(), o.fillers(), o.artifacts());
        return plan.toBlueprint();
    }

    @Override
    List<String> blueprintProblems(BlueprintDto b) {
        List<String> problems = new ArrayList<>(OutputCaseService.blueprintProblems(plan, b, form.minutes(), form.trap()));
        problems.addAll(ArtifactService.problems(plan, b, artifactKinds, artifactNames, e6));
        problems.addAll(sequencedIdProblems(plan));
        problems.addAll(hesitationProblems(plan));
        if (e6) problems.addAll(BlueprintService.materialProblems(b, false, form.minutes()));
        return problems;
    }

    /**
     * 설계도(사실, 시나리오, 사례 상황)에 가나다 차례 이름(부서가, 메모나)이 있으면 글과 사례 단계가 그 이름을 이어 써서 뒤에서 ID 검사에 걸린다(6차: 통과 4개 중 2개가 이것으로 한두 번 다시 만듦).
     * 글 단계까지 가기 전에 설계도 단계만 다시 만든다
     */
    static List<String> sequencedIdProblems(DevOutputBlueprintDto plan) {
        List<String> bad = OutputQualityService.badIdsInText(StageCallService.json(plan));
        return bad.isEmpty() ? List.of() : List.of("설계도에 차례 이름처럼 보이는 ID 가 있습니다: " + bad + ". " + OutputQualityService.ID_FIX);
    }

    /** 설계도의 판단 지점과 사실이 "맞았는지 확신이 없다" 틀이면 글 단계가 그대로 옮겨 쓰므로 설계도 단계에서 고친다(Q2) */
    static List<String> hesitationProblems(DevOutputBlueprintDto plan) {
        List<String> found = OutputQualityService.hesitations(StageCallService.json(plan.judgments()) + "\n" + StageCallService.json(plan.facts()));
        return found.isEmpty() ? List.of() : List.of("설계도의 판단 지점이나 사실에 화자 망설임 문장이 있습니다: " + found + ". " + OutputQualityService.HESITATION_FIX);
    }

    /** 결함 근거가 한 자료에 몰렸으면 코드가 가르는 사례의 근거 사실을 다른 근거 자료로 옮긴다(비개발 spreadTrapFacts 와 같은 방식) */
    @Override
    BlueprintDto codeFixed(BlueprintDto b) {
        return ArtifactService.spreadTrapFacts(b);
    }

    @Override
    List<GenCheckResultDto> blueprintOnlyChecks(BlueprintDto b) {
        return e6 ? List.of(MaterialGateService.evidence(b), MaterialGateService.confusing(b)) : List.of();
    }

    @Override
    List<String> blueprintReview(BlueprintDto b) {
        TaskReviewService reviewer = new TaskReviewService(calls);
        List<String> problems = reviewer.outputBlueprintProblems(b, samplePlans());
        reviewer.earlyWarnings().forEach(w -> blueprintFixes.add("설계도 조기 점검의 M2 지적은 경고로만 둠(실제 출력으로 하는 근거 점검이 마지막): " + TaskGeneratorService.clip(w)));
        return problems;
    }

    private CommandListDto commands() {
        return plan.commandList();
    }

    // ---- 2. 글 ----

    private DevWritingDto write(String feedback) {
        DevWritingDto w = calls.call(Stage.WRITING, OutputPromptService.writing(),
                TaskWritingService.input(bp, false, form.minutes(), feedback) + ArtifactService.writingLine(plan.artifactList(), artifactNames)
                        + TicketService.writingLine(bp, plan.artifactList()) + OutputIdService.writingLine(commands(), bp.api()) + LanguageRuleService.writingLine(), DevWritingDto.class);
        // 모델이 쓴 예 줄(→)은 뺀다. 입출력 형식과 공개 예시는 조립 때 코드가 붙인다
        List<String> requirements = ExampleLineService.withExamples(bp, nz(w.requirements()));
        List<String> description = ExampleLineService.descriptionWithoutExamples(bp, TaskWritingService.withoutRequirementLines(nz(w.description()), requirements));
        // 업무 자료는 설계도 artifacts 의 경로로만 받고, NOTES.md 는 만들지 않는다(notes 는 늘 빈 문자열)
        DevWritingDto cleaned = new DevWritingDto(description, requirements, "", w.taskFollowUp() == null ? "" : w.taskFollowUp(), ArtifactService.sanitized(plan, w),
                TicketService.sanitized(plan, w.ticket()));
        return withoutForeverZero(cleaned);
    }

    /** "지급액이 영원인"처럼 0원을 영원이라 쓴 말을 설명, 요구사항, 후속 질문, 자료에서 0원으로 고친다 */
    private static DevWritingDto withoutForeverZero(DevWritingDto w) {
        return new DevWritingDto(nz(w.description()).stream().map(OutputCaseService::withoutForeverZero).toList(),
                nz(w.requirements()).stream().map(OutputCaseService::withoutForeverZero).toList(), w.notes(), OutputCaseService.withoutForeverZero(w.taskFollowUp()),
                nz(w.artifactList()).stream().map(a -> new DevWritingDto.Artifact(a.path(), OutputCaseService.withoutForeverZero(a.content()))).toList(), w.ticket());
    }

    /** 모델이 쓴 글(코드가 붙인 입출력 형식 제외): 글 검사와 작성 단계 피드백에 쓴다 */
    private String modelText() {
        if (writing == null) return "";
        return String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()) + "\n" + writing.notes() + "\n" + writing.artifactText() + "\n" + TicketService.draftText(writing.ticket());
    }

    @Override
    public List<String> presentInText(List<String> sentences) {
        return StageRouteService.presentIn(modelText() + "\n" + String.join("\n", nz(writing == null ? null : writing.requirements())), sentences);
    }

    // ---- 3. 시작 코드 ----

    private DevCodeDto writeCode(String feedback) {
        String user = StageCallService.json(bp) + "\n\n[명령 목록]\n" + StageCallService.json(commands()) + "\n\n[공개 예시 계획]\n" + StageCallService.json(samplePlans())
                + (feedback.isEmpty() ? "" : "\n\n" + feedback) + LanguageRuleService.codeLine();
        int notesChars = writing == null ? TaskPromptService.ASSUMED_NOTES_CHARS : neededArtifactChars(writing);
        DevCodeDto c = calls.call(Stage.CODE, TaskPromptService.outputCode(TaskPromptService.outputDepth(form.minutes(), e6), e6, form.minutes(), notesChars), user, DevCodeDto.class);
        return new DevCodeDto(FeatureCheckService.withStubs(bp.api(), classesOnly(c.files())));
    }

    /** 시작 코드를 CODE 직후 다시 쓰는 최대 횟수(컴파일되지 않을 때) */
    static final int CODE_COMPILE_REWRITES = 2;

    /**
     * 시작 코드를 쓰고 바로 생성 Main 과 컴파일해 본다(10차 검토 pickup: 명령 목록과 다른 API 를 쓴 시작 코드가 사례 단계 끝에서야 걸려 정답, 사례, 필러 단계가 헛돌았다).
     * 컴파일되지 않으면 오류 문구와 명령 목록의 시그니처를 알려 그 자리에서 다시 쓴다(최대 CODE_COMPILE_REWRITES 번). 그래도 안 되면 뒤의 검사가 잡는다
     */
    private DevCodeDto writeCompilableCode(String feedback) {
        DevCodeDto c = writeCode(feedback);
        String main = mains.javaMain(commands());
        for (int i = 0; i < CODE_COMPILE_REWRITES; i++) {
            OutputCaseService.Outputs r = OutputCaseService.run(runner, c.files(), List.of(), main, List.of(new OutputCaseDto("sample_0", "", false, "", "", null, null)));
            if (r.compiled()) break;
            blueprintFixes.add("시작 코드가 생성한 Main 과 컴파일되지 않아 시작 코드만 다시 씀: " + r.compileProblem());
            c = writeCode((feedback.isEmpty() ? "" : feedback + "\n\n") + "앞서 쓴 시작 코드가 생성한 Main 과 함께 컴파일되지 않았습니다: " + r.compileProblem()
                    + ". [명령 목록]의 클래스 이름, 생성자 인자, 메서드 이름과 시그니처(정수는 long)를 그대로 지키고 다른 메서드나 생성자로 바꾸지 마세요.");
        }
        return c;
    }

    /** 필요한 묶음에 드는 업무 자료(근거 자료)의 글자 수: 시작 코드 글자 수 범위에서 빼는 값 */
    private int neededArtifactChars(DevWritingDto w) {
        List<String> evidence = plan.artifactList().stream().filter(a -> ArtifactService.EVIDENCE.equals(a.role())).map(DevOutputBlueprintDto.Artifact::path).toList();
        return w.artifactList().stream().filter(a -> evidence.contains(a.path())).mapToInt(a -> a.content() == null ? 0 : a.content().length()).sum();
    }

    private List<DevOutputBlueprintDto.CasePlan> samplePlans() {
        return plan.plans().stream().filter(c -> c.name() != null && c.name().startsWith(OutputCaseDto.SAMPLE)).toList();
    }

    /** 모델이 쓴 파일 중 클래스(src/…, Main 제외)만. Main 은 코드가 만들고 테스트·사례 파일은 없다 */
    private static List<FileDraft> classesOnly(List<FileDraft> files) {
        return nz(files).stream().filter(f -> f != null && f.path() != null && f.content() != null && f.path().startsWith("src/")
                && !OutputCaseService.readOnly(f.path())).toList();
    }

    // ---- 4. 정답 쪽 ----

    private DevOutputAnswerDto answer(String feedback) {
        StringBuilder sb = new StringBuilder("설계도:\n").append(StageCallService.json(BlueprintService.withoutFacts(bp)));
        sb.append("\n\n[명령 목록]\n").append(StageCallService.json(commands()));
        sb.append("\n\n[사례 계획]\n").append(StageCallService.json(plan.plans()));
        sb.append("\n\n[응시자에게 보이는 글]\n").append(modelText());
        for (var f : code.files()) sb.append("\n[파일 ").append(f.path()).append("]\n").append(f.content()).append('\n');
        for (var a : writing.artifactList()) sb.append("\n[파일 ").append(a.path()).append("]\n").append(a.content()).append('\n');
        if (!feedback.isEmpty()) sb.append("\n\n").append(feedback);
        DevOutputAnswerDto a = calls.call(Stage.ANSWER, OutputPromptService.answer(form.minutes()), sb.toString(), DevOutputAnswerDto.class);
        List<DevDraftDto.AltSolution> given = nz(a.altSolutions()).stream().filter(Objects::nonNull).map(x -> new DevDraftDto.AltSolution(x.note(), classesOnly(x.files()))).toList();
        judgmentAlts = JudgmentAltService.judgmentOnly(given).stream().filter(x -> !x.files().isEmpty()).toList();
        List<DevDraftDto.AltSolution> alts = JudgmentAltService.structuralOnly(given);
        List<DevDraftDto.WrongFix> wrongs = nz(a.wrongFixes()).stream().filter(Objects::nonNull).map(x -> new DevDraftDto.WrongFix(x.reason(), classesOnly(x.files()))).toList();
        return new DevOutputAnswerDto(a.answer(), classesOnly(a.solution()), alts, wrongs);
    }

    // ---- 5. 사례 ----

    /**
     * 사례 단계: (rewrite 면) 계획한 사례마다 입력을 받고, Java 정답 + 생성 Main 으로 돌려 기대 출력을 만든다.
     * 형식이 틀리거나 정답에서도 ERROR 뿐인 사례는 그 사례만 이유를 알려 다시 쓰게 한다(최대 CASE_REWRITES 번). 끝에 한 번 더 돌려 출력이 같은지 본다
     */
    private void cases(boolean rewrite, String feedback) {
        List<OutputCaseDto> current = rewrite ? planned() : cases.stream().map(c -> c.withInput(c.input())).toList();
        if (rewrite) current = withIds(merge(current, writeInputs(current, current, feedback)));
        String main = mains.javaMain(commands());
        Set<String> thresholdTimes = BoundaryMutantService.thresholds(code.files(), answer.solution(), boundaryText()).stream().filter(t -> t.contains(":")).collect(java.util.stream.Collectors.toSet());
        List<GenCheckResultDto> found = new ArrayList<>();
        OutputCaseService.Outputs run = null;
        Map<String, String> bad = Map.of();
        String boundaryLeft = null, judgmentLeft = null;
        GenCheckResultDto boundaryWarn = null; // 앞 라운드에서 남은 경고도 마지막까지 가져간다(마지막 라운드에 검사를 못 돌려도 보고서에 남는다)
        boolean boundaryChecked = false;
        Map<String, String> boundaryTried = new LinkedHashMap<>(); // 경계 변형 때문에 이미 다시 쓴 사례 이름 -> 그때의 입력
        Map<String, Integer> boundarySeen = new HashMap<>(); // 경계 변형 -> 연속으로 살아남은 라운드 수
        for (int round = 0; round <= CASE_REWRITES; round++) {
            Map<String, String> problems = new LinkedHashMap<>(formatProblems(current));
            List<OutputCaseDto> readable = current.stream().filter(c -> !problems.containsKey(c.name())).toList();
            run = readable.isEmpty() ? new OutputCaseService.Outputs(true, null, Map.of(), Map.of())
                    : OutputCaseService.run(runner, code.files(), answer.solution(), main, readable);
            if (!run.compiled()) break;
            problems.putAll(OutputCaseService.runProblems(readable, run));
            bad = new LinkedHashMap<>(problems);
            // 설명·업무 자료의 시연과 값이 겹치는 사례도 이 단계 안에서(작업 전체 시도를 늘리지 않고) 그 사례만 다시 쓴다. 끝까지 남으면 마지막 검사(숨은 사례가 시연과 다름)가 잡는다
            overlapProblems(current).forEach(problems::putIfAbsent);
            OutputCaseService.basisBoundaryProblems(current, thresholdTimes).forEach(problems::putIfAbsent);
            OutputCaseService.priorValueProblems(current, thresholdTimes, boundaryText()).forEach(problems::putIfAbsent);
            // M3: 다른 문제가 없을 때 경계 변형 오답이 required 를 모두 통과하는지 본다. 통과하면 필수 사례 하나를 경계 정각 값으로 다시 쓴다(끝까지 남으면 마지막 검사가 잡는다)
            boundaryLeft = null;
            judgmentLeft = null;
            boundaryChecked = false;
            // 판단 지점의 다른 선택을 적용한 풀이가 required, sample 에서 정답과 다른 출력을 내면 그 사례를 다시 쓴다(끝까지 남으면 마지막 검사가 잡는다)
            if (problems.isEmpty()) {
                Map<String, String> judgment = judgmentProblems(current, run, main);
                if (!judgment.isEmpty() && round < CASE_REWRITES) problems.putAll(judgment);
                else if (!judgment.isEmpty()) judgmentLeft = String.join(" / ", judgment.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).toList());
            }
            // 계획과 실제 출력의 어긋남은 다시 쓰지 않고 계획 점검 경고(planMatch)로만 남긴다(계획은 문서 숫자, 사례는 새 값이라 다시 써도 그대로다)
            if (problems.isEmpty()) {
                boundaryChecked = true;
                BoundaryMutantService.Survivors found2 = BoundaryMutantService.demotePersistent(survivingMutants(current, run, main), boundarySeen);
                boundaryWarn = found2.unproven().isEmpty() ? null
                        : new GenCheckResultDto(TaskGeneratorService.WARN_CHECK, false, BoundaryMutantService.unprovenWarning(found2.unproven()), GenCheckResultDto.WARN);
                List<BoundaryMutantService.Mutant> surviving = found2.proven();
                if (!surviving.isEmpty()) boundaryCarry = BoundaryMutantService.feedback(surviving);
                if (!surviving.isEmpty() && round < CASE_REWRITES) {
                    // 살아남은 변형마다 (겹치지 않게) 필수 사례 하나씩 경계 값으로 다시 쓴다
                    List<BoundaryMutantService.Mutant> shown = surviving.stream().limit(BoundaryMutantService.MAX_FEEDBACK).toList();
                    for (var m : shown) {
                        String name = boundaryRedoName(current, m, problems.keySet());
                        String prior = boundaryTried.get(name);
                        // 같은 사례를 같은 피드백으로 두 번 다시 쓰면 같은 답이 나온다: 두 번째부터는 앞서 쓴 입력과 남은 변형 전부를 함께 알린다
                        problems.put(name, BoundaryMutantService.feedback(List.of(m)) + (prior == null ? "" : "\n" + BoundaryMutantService.retryNote(surviving, prior)));
                        boundaryTried.put(name, current.stream().filter(c -> c.name().equals(name)).map(OutputCaseDto::input).findFirst().orElse(""));
                    }
                } else if (!surviving.isEmpty()) boundaryLeft = BoundaryMutantService.feedback(surviving);
            }
            if (problems.isEmpty() || round == CASE_REWRITES) break;
            List<OutputCaseDto> redo = current.stream().filter(c -> problems.containsKey(c.name())).toList();
            List<OutputCaseDto> beforeRedo = current;
            current = withIds(merge(current, writeInputs(redo, current, rewriteFeedback(redo, problems))));
            current = keepFlawSeparating(beforeRedo, current, boundaryTried.keySet(), main);
        }
        if (!run.compiled()) {
            found.add(new GenCheckResultDto(OutputCaseService.ANSWER_RUN_CHECK, false, "정답 코드가 생성한 Main 과 함께 컴파일되지 않아 기대 출력을 만들지 못했습니다: " + run.compileProblem()
                    + ". 정답은 명령 목록의 클래스 이름·생성자·메서드 시그니처를 그대로 지켜야 합니다."));
            current = current.stream().map(c -> c.withExpected(null)).toList();
        } else {
            OutputCaseService.Outputs first = run;
            current = current.stream().map(c -> c.withExpected(OutputCaseService.fileText(first.outputs().get(c.name())))).toList();
            found.add(new GenCheckResultDto(OutputCaseService.ANSWER_RUN_CHECK, true, "정답 코드로 사례 " + first.outputs().size() + "개의 기대 출력을 만들었습니다."));
            found.add(bad.isEmpty() ? new GenCheckResultDto(OutputCaseService.CASE_INPUT_CHECK, true, "모든 사례 입력이 Main 에서 정상으로 읽혔습니다.")
                    : new GenCheckResultDto(OutputCaseService.CASE_INPUT_CHECK, false, describe(bad)));
            found.add(reproducible(current, main, first));
            current = alignSeparators(current);
            found.add(planMatch(current));
            found.add(listOrder(current, first));
            if (boundaryLeft != null) found.add(new GenCheckResultDto(BoundaryMutantService.CHECK, false, boundaryLeft));
            if (!boundaryChecked) { // 마지막 라운드에 다른 문제가 남아 경계 변형 검사를 못 돌렸다
                found.add(new GenCheckResultDto(TaskGeneratorService.WARN_CHECK, false, "마지막 라운드에 다른 문제가 남아 경계 변형 검사(한 칸 아래 경계 등)를 돌리지 못했습니다", GenCheckResultDto.WARN));
            }
            if (boundaryWarn != null) found.add(boundaryWarn);
            if (judgmentLeft != null) found.add(new GenCheckResultDto(JudgmentAltService.CHECK, false, judgmentLeft));
            edgeLeft = null;
            current = chooseBasis(current, feedback);
            if (edgeLeft != null) found.add(edgeLeft);
        }
        found.add(startCompiles(main, current));
        cases = current;
        caseChecks = found;
    }

    /**
     * 근거 고르기: 사례 입력과 실제 기대 출력이 나온 뒤에, 설계도 사실 목록(글에 그대로 있는 업무 자료 사실)에서 사례마다 근거 사실을 번호로 고른다.
     * 설계도가 입력과 출력을 모르는 채 미리 정한 근거는 실제 출력과 어긋나 근거 점검(BACKING)이 걸리는 가장 큰 이유였다(첫 시도 실패의 77%).
     * 못 고른 사례는 설계도가 정한 근거를 그대로 둔다. 근거 점검이 근거가 안 가른다고 하면 이 단계(CASES)만 다시 돌고, 그때 지적을 같이 준다
     */
    private List<OutputCaseDto> chooseBasis(List<OutputCaseDto> current, String feedback) {
        List<OutputCaseDto> hidden = OutputBasisService.hidden(current);
        String written = modelText();
        List<BlueprintDto.Fact> pool = OutputBasisService.pool(bp.facts()).stream().filter(f -> GenTextService.containsLike(written, f.text())).toList();
        if (hidden.isEmpty() || pool.isEmpty()) return current;
        try {
            String input = OutputBasisService.input(commands(), bp.flaws(), pool, hidden) + (feedback.isEmpty() ? "" : "\n\n[이전 점검 지적]\n" + feedback);
            BasisPickDto pick = calls.call(Stage.CASES, OutputBasisService.LABEL, OutputPromptService.BASIS, input, BasisPickDto.class);
            Set<String> limits = BoundaryMutantService.thresholds(code.files(), answer.solution(), boundaryText());
            List<String> empty = OutputBasisService.emptyBasisNames(pick, hidden);
            List<String> demote = List.of();
            if (!empty.isEmpty()) { // 근거 사실을 못 골랐다: 사례 단계는 다시 돌지 않고 BASIS 만 한 번 다시 묻는다. 그래도 비면 optional 로 내린다
                String ask = input + "\n\n[다시 묻기]\n다음 사례는 근거 사실을 하나도 고르지 못했습니다: " + String.join(", ", empty)
                        + ". 사례의 값을 정하는 사실(특히 한도 값이 든 사실)의 번호를 사실 목록에서 반드시 고르세요. " + OutputBasisService.limitFactHint(pool, limits);
                BasisPickDto again = calls.call(Stage.CASES, OutputBasisService.LABEL, OutputPromptService.BASIS, ask, BasisPickDto.class);
                Map<String, String> pickedAgain = OutputBasisService.basisByCase(again, pool);
                demote = empty.stream().filter(n -> !pickedAgain.containsKey(n)).toList();
                pick = again;
            }
            Map<String, String> picked = OutputBasisService.basisByCase(pick, pool);
            String mainClass = mains.javaMain(commands());
            Map<String, String> edges = OutputBasisService.unstatedEdges(pick, hidden, limits, c -> variant -> sameOutputWith(mainClass, c, variant));
            if (!edges.isEmpty()) {
                edgeLeft = new GenCheckResultDto(OutputBasisService.EDGE_CHECK, false, edges.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).collect(java.util.stream.Collectors.joining(" / ")));
            }
            if (picked.size() < hidden.size()) blueprintFixes.add("근거 고르기에서 " + (hidden.size() - picked.size()) + "개 사례는 못 골라 설계도의 근거를 그대로 둠");
            List<OutputCaseDto> withBasis = OutputBasisService.withBasis(current, picked);
            if (demote.isEmpty()) return withBasis;
            blueprintFixes.add("근거 고르기를 다시 물어도 근거 사실을 못 골라 optional 사례로 내림: " + String.join(", ", demote));
            return OutputBasisService.demoted(withBasis, demote);
        } catch (com.pair.infra.ai.AiUnavailableException e) {
            blueprintFixes.add("근거 고르기 호출 실패, 설계도의 근거를 그대로 둠: " + e.getMessage());
            return current;
        }
    }

    /** 사례 입력을 variant 로 바꿔 정답 코드로 돌렸을 때 출력이 원래 기대 출력과 같은가(못 돌리면 다르다고 본다) */
    private boolean sameOutputWith(String main, OutputCaseDto c, String variant) {
        OutputCaseService.Outputs r = OutputCaseService.run(runner, code.files(), answer.solution(), main, List.of(c.withInput(variant)));
        return r.compiled() && r.outputs().containsKey(c.name()) && Objects.equals(OutputCaseService.fileText(r.outputs().get(c.name())), c.expected());
    }

    /**
     * 계획과 실제 출력이 이은 기호(";" 와 ",")만 다르면 글, 설계도, 계획, 사례 근거 속 계획 줄의 인용을 실제 줄로 맞춘다(12차 검토 rental).
     * 바꾼 뒤에는 계획도 실제와 같아져 계획 점검이 통과한다
     */
    private List<OutputCaseDto> alignSeparators(List<OutputCaseDto> list) {
        Map<String, String> planned = new LinkedHashMap<>();
        plan.plans().forEach(p -> planned.put(p.name(), p.expected()));
        Map<String, String> fixes = OutputCaseService.separatorFixes(planned, list);
        if (fixes.isEmpty()) return list;
        UnaryOperator<String> fix = t -> OutputCaseService.applyFixes(t, fixes);
        blueprintFixes.add("계획과 실제 출력이 이은 기호만 달라 글과 근거의 인용을 실제 기호로 맞춤: " + String.join(", ", fixes.keySet()));
        return mapAllText(list, fix);
    }

    /** 글, 설계도, 계획, 사례 근거에 같은 글자 바꾸기를 적용한다(서로 인용한 문장이 어긋나지 않게) */
    private List<OutputCaseDto> mapAllText(List<OutputCaseDto> list, UnaryOperator<String> fix) {
        writing = writing.mapText(fix);
        bp = bp.mapText(fix);
        plan = new DevOutputBlueprintDto(plan.title(), plan.summary(), plan.code(), plan.category(), plan.competencies(), plan.scenario(), plan.api(),
                plan.facts() == null ? null : plan.facts().stream().map(f -> f == null ? null : new BlueprintDto.Fact(fix.apply(f.text()), f.place())).toList(),
                plan.flaws(), plan.judgments(), plan.trapKeywords(), plan.commandList(),
                plan.cases() == null ? null : plan.cases().stream().map(c -> c == null ? null : new DevOutputBlueprintDto.CasePlan(c.name(), c.situation(), fix.apply(c.expected()), fix.apply(c.basis()), c.targetsFlaw())).toList(),
                plan.neededFiles(), plan.fillers(), plan.artifacts());
        return list.stream().map(c -> new OutputCaseDto(c.name(), c.target(), c.targetsFlaw(), fix.apply(c.basis()), c.input(), c.expected(), c.plan())).toList();
    }

    /**
     * 말끔히 하기(12차 검토): 설명과 자료의 가운데점(·)을 쉼표로, answer.md 에서 사례 계획을 말하는 절을 지운다.
     * 글과 설계도 근거를 같이 바꿔 근거 문장이 글에 그대로 있는지 보는 검사가 어긋나지 않게 한다
     */
    private void tidyText() {
        cases = mapAllText(cases, OutputCaseService::withoutMiddleDot);
        answer = new DevOutputAnswerDto(OutputCaseService.withoutMiddleDot(OutputCaseService.withoutPlanSections(answer.answer())), answer.solution(), answer.altSolutions(), answer.wrongFixes());
    }

    /** 정답 출력의 목록 줄이 명령 목록의 order(이름순, 값 순)를 지키는지(순서는 요구사항에 코드가 적으므로 정답이 어기면 정답 쪽 문제) */
    private GenCheckResultDto listOrder(List<OutputCaseDto> list, OutputCaseService.Outputs run) {
        List<String> bad = OutputCaseService.orderRunProblems(commands(), list, run.outputs());
        return bad.isEmpty() ? new GenCheckResultDto(OutputCaseService.ORDER_CHECK, true, "목록 출력이 정한 순서(이름순, 값 순)와 같습니다.")
                : new GenCheckResultDto(OutputCaseService.ORDER_CHECK, false, String.join(" / ", bad) + ". 정답이 목록을 명령 목록의 order 대로 정렬해 돌려줘야 합니다");
    }

    /** 설명과 업무 자료 전체(경계 말과 경계 상수의 근거) */
    private String boundaryText() {
        return String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()) + "\n" + writing.notes() + "\n" + writing.artifactText();
    }

    /**
     * 경계 변형 중 required 사례를 모두 통과하는 것 전부(없으면 빈 목록). 컴파일되지 않는 변형은 건너뛴다.
     * 다른 사례(optional, sample)가 가르는 변형(진짜 경계 누락)을 앞에 둔다: 어느 사례도 못 가르는 변형은 뒤로 간다
     */
    private BoundaryMutantService.Survivors survivingMutants(List<OutputCaseDto> list, OutputCaseService.Outputs base, String main) {
        List<OutputCaseDto> required = list.stream().filter(c -> OutputRunService.required(c.name()) && base.outputs().containsKey(c.name())).toList();
        if (required.isEmpty()) return new BoundaryMutantService.Survivors(List.of(), List.of());
        List<OutputCaseDto> others = list.stream().filter(c -> !OutputRunService.required(c.name()) && base.outputs().containsKey(c.name())).toList();
        List<BoundaryMutantService.Mutant> proven = new ArrayList<>(), unproven = new ArrayList<>();
        for (var m : BoundaryMutantService.mutants(code.files(), answer.solution(), boundaryText())) {
            List<FileDraft> overlay = new ArrayList<>(answer.solution());
            overlay.removeIf(f -> f != null && m.path().equals(f.path()));
            overlay.add(new FileDraft(m.path(), m.content()));
            OutputCaseService.Outputs r = OutputCaseService.run(runner, code.files(), overlay, main, required);
            if (!r.compiled()) continue;
            boolean differs = required.stream().anyMatch(c -> !Objects.equals(base.outputs().get(c.name()), r.outputs().get(c.name())));
            if (differs) continue;
            boolean otherDiffers = !others.isEmpty() && othersDiffer(overlay, main, others, base);
            (otherDiffers ? proven : unproven).add(m);
        }
        return new BoundaryMutantService.Survivors(proven, unproven);
    }

    /** 판단 지점의 다른 선택 풀이로 sample, required 를 돌려 정답과 다른 출력이 나온 사례 → 다시 쓰라는 안내(풀이가 없거나 컴파일되지 않으면 빈 맵) */
    private Map<String, String> judgmentProblems(List<OutputCaseDto> list, OutputCaseService.Outputs base, String main) {
        if (judgmentAlts.isEmpty()) return Map.of();
        List<OutputCaseDto> target = list.stream().filter(c -> (c.sample() || OutputRunService.required(c.name())) && base.outputs().containsKey(c.name())).toList();
        if (target.isEmpty()) return Map.of();
        List<Map<String, String>> each = new ArrayList<>();
        for (var alt : judgmentAlts) {
            List<FileDraft> overlay = new ArrayList<>(answer.solution());
            for (var f : nz(alt.files())) {
                overlay.removeIf(x -> x != null && f.path().equals(x.path()));
                overlay.add(f);
            }
            OutputCaseService.Outputs r = OutputCaseService.run(runner, code.files(), overlay, main, target);
            if (r.compiled()) each.add(JudgmentAltService.problems(alt.note(), target, base.outputs(), r.outputs()));
        }
        return JudgmentAltService.merged(each);
    }

    /**
     * 경계 때문에 다시 쓴 사례 중 결함을 겨누는 사례가 시작 코드와 정답이 같은 출력을 내게 바뀌었으면(결함을 못 가르게 됨) 이전 입력으로 되돌린다(19차 repair 2시도).
     * names: 경계 변형으로 다시 쓴 사례 이름
     */
    private List<OutputCaseDto> keepFlawSeparating(List<OutputCaseDto> before, List<OutputCaseDto> after, Set<String> names, String main) {
        List<OutputCaseDto> out = new ArrayList<>(after);
        for (int i = 0; i < out.size(); i++) {
            OutputCaseDto now = out.get(i);
            OutputCaseDto old = before.stream().filter(c -> c.name().equals(now.name())).findFirst().orElse(null);
            if (old == null || !now.targetsFlaw() || !names.contains(now.name()) || Objects.equals(old.input(), now.input()) || now.input() == null) continue;
            OutputCaseService.Outputs start = OutputCaseService.run(runner, code.files(), List.of(), main, List.of(now));
            OutputCaseService.Outputs solved = OutputCaseService.run(runner, code.files(), answer.solution(), main, List.of(now));
            if (start.compiled() && solved.compiled() && start.outputs().containsKey(now.name()) && Objects.equals(start.outputs().get(now.name()), solved.outputs().get(now.name()))) {
                blueprintFixes.add("경계로 다시 쓴 " + now.name() + " 이 시작 코드와 정답의 출력을 같게 만들어(결함을 못 가름) 이전 입력으로 되돌림");
                out.set(i, old);
            }
        }
        return out;
    }

    private boolean othersDiffer(List<FileDraft> overlay, String main, List<OutputCaseDto> others, OutputCaseService.Outputs base) {
        OutputCaseService.Outputs r = OutputCaseService.run(runner, code.files(), overlay, main, others);
        return r.compiled() && others.stream().anyMatch(c -> !Objects.equals(base.outputs().get(c.name()), r.outputs().get(c.name())));
    }

    /**
     * 경계 사례로 다시 쓸 필수 사례: 변형 줄이 속한 메서드를 (직접 또는 거쳐서) 부르는 명령을 쓰는 required 중 결함을 겨누지 않는 마지막(없으면 그중 마지막).
     * 그런 사례가 없으면 전체 required 에서 같은 기준으로 고른다(10차 검토 workshop: AFFORDABLE 줄의 경계를 PAYABLE 사례를 고쳐 헛돌았다)
     */
    private String boundaryRedoName(List<OutputCaseDto> list, BoundaryMutantService.Mutant m, Set<String> taken) {
        List<OutputCaseDto> all = list.stream().filter(c -> OutputRunService.required(c.name())).toList();
        List<OutputCaseDto> free = all.stream().filter(c -> !taken.contains(c.name())).toList();
        List<OutputCaseDto> required = free.isEmpty() ? all : free;
        Set<String> methods = BoundaryMutantService.callers(answer.solution(), m.method());
        Set<String> names = new java.util.HashSet<>();
        commands().commands().forEach(c -> {
            if (methods.contains(c.method())) names.add(c.name());
        });
        List<OutputCaseDto> using = required.stream().filter(c -> usesCommand(c.input(), names)).toList();
        List<OutputCaseDto> pool = using.isEmpty() ? required : using;
        return boundaryRedoPick(pool).name();
    }

    /** 결함을 겨누지 않는 required 를 먼저 고른다(경계 정각 값으로 쓰다 결함을 못 가르게 되는 일을 막는다). 없으면 마지막 */
    static OutputCaseDto boundaryRedoPick(List<OutputCaseDto> pool) {
        return pool.stream().filter(c -> !c.targetsFlaw()).reduce((a, b) -> b).orElse(pool.getLast());
    }

    /** 입력의 어느 줄이 names 의 명령으로 시작하는가 */
    private static boolean usesCommand(String input, Set<String> names) {
        if (input == null || names.isEmpty()) return false;
        return input.lines().anyMatch(l -> names.contains(l.strip().split("\\s+", 2)[0]));
    }

    private Map<String, String> overlapProblems(List<OutputCaseDto> list) {
        return OutputQualityService.overlapByCase(list, writing.description(), writing.notes() + "\n" + writing.artifactText());
    }

    /** 계획에서 만든 빈 사례 목록(입력·기대 출력 없음) */
    private List<OutputCaseDto> planned() {
        return plan.plans().stream().map(p -> new OutputCaseDto(p.name(), p.situation(), p.targetsFlaw(), p.basis(), null, null, planNames.get(p.name()))).toList();
    }

    /** all: 지금까지의 모든 사례(공개 예시의 값을 금지 값 목록에 넣는다) */
    private CaseInputDto writeInputs(List<OutputCaseDto> wanted, List<OutputCaseDto> all, String feedback) {
        Map<String, DevOutputBlueprintDto.CasePlan> byName = new LinkedHashMap<>();
        plan.plans().forEach(p -> byName.put(p.name(), p));
        StringBuilder sb = new StringBuilder("[명령 목록]\n").append(StageCallService.json(commands()));
        sb.append("\n\n[공개 API]\n").append(String.join("\n", nz(bp.api())));
        sb.append("\n\n[쓸 사례]\n").append(StageCallService.json(wanted.stream().map(c -> byName.get(c.name())).filter(Objects::nonNull).toList()));
        for (var f : code.files()) sb.append("\n[시작 코드 ").append(f.path()).append("]\n").append(f.content()).append('\n');
        String forbidden = OutputQualityService.forbiddenValues(writing.description(), writing.notes() + "\n" + writing.artifactText(),
                all.stream().filter(OutputCaseDto::sample).toList(), BoundaryMutantService.thresholds(code.files(), answer.solution(), boundaryText()));
        if (!forbidden.isEmpty()) sb.append('\n').append(forbidden).append('\n');
        if (!feedback.isEmpty()) sb.append("\n\n").append(feedback);
        if (!boundaryCarry.isEmpty() && !feedback.contains(boundaryCarry)) sb.append("\n\n[앞 시도에서 경계 변형이 살아남아 요구한 것: 이번에도 필수 사례가 함께 지켜야 합니다]\n").append(boundaryCarry);
        return calls.call(Stage.CASES, OutputPromptService.CASES, sb.toString(), CaseInputDto.class);
    }

    /** 입력의 ID 인자(이름이 id·번호·코드로 끝나는 문자열 인자)를 코드가 R-2031 꼴 번호로 채운다 */
    private List<OutputCaseDto> withIds(List<OutputCaseDto> list) {
        return OutputIdService.filled(commands(), bp.api(), list);
    }

    /** 받은 입력을 이름으로 맞춰 넣는다(계획에 없는 이름은 버리고, 받지 못한 사례는 이전 입력을 둔다) */
    private static List<OutputCaseDto> merge(List<OutputCaseDto> current, CaseInputDto got) {
        Map<String, String> inputs = new LinkedHashMap<>();
        if (got != null) nz(got.cases()).stream().filter(i -> i != null && i.name() != null && i.input() != null)
                .forEach(i -> inputs.putIfAbsent(i.name().strip(), i.input()));
        return current.stream().map(c -> inputs.containsKey(c.name()) ? c.withInput(OutputCaseService.fileText(inputs.get(c.name()))) : c).toList();
    }

    private Map<String, String> formatProblems(List<OutputCaseDto> list) {
        Map<String, String> out = new LinkedHashMap<>();
        for (var c : list) {
            List<String> p = OutputCaseService.inputProblems(commands(), c.input());
            if (!p.isEmpty()) out.put(c.name(), String.join(" / ", p));
        }
        return out;
    }

    private static String rewriteFeedback(List<OutputCaseDto> redo, Map<String, String> problems) {
        StringBuilder sb = new StringBuilder("아래 사례의 입력이 문제로 걸렸습니다. 이 사례들만 계획대로 다시 쓰세요:");
        for (var c : redo) sb.append("\n- ").append(c.name()).append(": ").append(problems.get(c.name())).append("\n  이전 입력:\n").append(c.input() == null ? "(없음)" : c.input().indent(4).stripTrailing());
        return sb.toString();
    }

    private static String describe(Map<String, String> bad) {
        List<String> parts = new ArrayList<>();
        bad.forEach((name, why) -> parts.add(name + ": " + why));
        return "다시 써도 읽히지 않거나 정답에서 ERROR 만 나오는 사례 입력: " + String.join(" / ", parts);
    }

    /** 같은 입력을 한 번 더 돌려 출력이 같은지(현재 시각·난수·순서 없는 모음이 출력에 섞이면 달라진다) */
    private GenCheckResultDto reproducible(List<OutputCaseDto> list, String main, OutputCaseService.Outputs first) {
        List<OutputCaseDto> ran = list.stream().filter(c -> first.outputs().containsKey(c.name())).toList();
        if (ran.isEmpty()) return new GenCheckResultDto(OutputCaseService.REPRO_CHECK, true, "돌린 사례가 없어 확인하지 않았습니다.", GenCheckResultDto.WARN);
        OutputCaseService.Outputs second = OutputCaseService.run(runner, code.files(), answer.solution(), main, ran);
        List<String> differ = ran.stream().map(OutputCaseDto::name).filter(n -> !Objects.equals(first.outputs().get(n), second.outputs().get(n))).toList();
        return differ.isEmpty() ? new GenCheckResultDto(OutputCaseService.REPRO_CHECK, true, "두 번 돌린 출력이 사례 " + ran.size() + "개 모두 같습니다.")
                : new GenCheckResultDto(OutputCaseService.REPRO_CHECK, false, "두 번 돌린 출력이 다른 사례: " + differ
                        + ". 정답이 현재 시각·난수·순서 없는 모음(HashMap·HashSet)의 순서를 출력에 쓰지 않게 하세요.");
    }

    /**
     * 설계도가 계획한 기대 결과(expected, " / " 로 이은 줄)와 정답으로 만든 기대 출력을 비교한다. 경고만 한다:
     * 다르면 계획 값이 틀렸거나 정답·입력이 계획과 다른 것이라 검수자가 본다(계획은 모델의 어림이고 기준은 정답 실행이다)
     */
    private GenCheckResultDto planMatch(List<OutputCaseDto> list) {
        Map<String, String> planned = new LinkedHashMap<>();
        plan.plans().forEach(p -> planned.put(p.name(), p.expected()));
        List<String> differ = new ArrayList<>();
        for (var c : list) {
            String want = planned.get(c.name());
            if (c.expected() == null || want == null || want.isBlank()) continue;
            if (!OutputCaseService.normalize(OutputCaseService.plannedLines(want)).equals(OutputCaseService.normalize(c.expected()))) {
                differ.add(c.name() + " (계획 " + want + ", 실제 " + c.expected().replace("\n", " / ") + ")");
            }
        }
        return differ.isEmpty() ? new GenCheckResultDto(OutputCaseService.PLAN_CHECK, true, "모든 사례의 기대 출력이 설계도 계획과 같습니다.")
                : new GenCheckResultDto(OutputCaseService.PLAN_CHECK, false, "계획과 다른 사례: " + String.join("; ", differ), GenCheckResultDto.WARN);
    }

    /** 시작 코드(클래스)가 생성 Main 과 함께 컴파일되는지: 시그니처가 명령 목록과 어긋나면 응시자가 아무것도 실행하지 못한다 */
    private GenCheckResultDto startCompiles(String main, List<OutputCaseDto> list) {
        List<OutputCaseDto> samples = list.stream().filter(OutputCaseDto::sample).filter(c -> c.input() != null).toList();
        OutputCaseService.Outputs r = OutputCaseService.run(runner, code.files(), List.of(), main, samples);
        return r.compiled() ? new GenCheckResultDto(OutputCaseService.START_COMPILE_CHECK, true, "시작 코드가 생성한 Main 과 함께 컴파일됩니다.")
                : new GenCheckResultDto(OutputCaseService.START_COMPILE_CHECK, false, "시작 코드가 생성한 Main 과 함께 컴파일되지 않습니다: " + r.compileProblem()
                        + ". 명령 목록의 클래스 이름·생성자 인자·메서드 시그니처(정수는 long)를 그대로 두세요.");
    }

    // ---- 6. 관련 적은 자료 ----

    /** 이번 관련 적은 자료 단계에서 작은 필러만 다시 쓴 횟수(크기 검사가 경고로 내릴지 정한다) */
    private int sizeRewrites;

    /**
     * 관련 적은 자료를 쓴다. 작은 필러(크기 계획에서 필요한 클래스 크기로 맞춘 절반)는 "정확히 N자 안팎, 최대 1.2N자"로만 쓰게 하고,
     * 크기 검사에 걸리면 가장 작은 필러 2개만 FillerService.SIZE_REWRITES 번까지 다시 쓴다(필러 전체를 다시 쓰지 않는다)
     */
    private FillerDto fill(String feedback) {
        sizeRewrites = 0;
        if (bp.fillers().isEmpty()) return new FillerDto(List.of());
        Map<String, String> mats = materials(assemble(null));
        int neededChars = MaterialGateService.bundleChars(mats, bp.neededFiles());
        int per = MaterialGateService.perFillerChars(bp, neededChars, limits);
        List<Integer> needed = neededSizes(mats);
        Map<String, Integer> sizes = FillerService.devSizes(bp.fillers().stream().map(BlueprintDto.Filler::path).toList(), needed, per);
        Set<String> small = FillerService.smallPaths(sizes);
        FillerDto result = FillerService.sanitized(FillerService.merge(calls.callParallel(Stage.FILLER, TaskPromptService.filler(false),
                FillerService.inputs(bp, sizes, feedback, null, small), FillerDto.class)), bp);
        while (sizeRewrites < FillerService.SIZE_REWRITES && FillerService.neededHiddenBySize(needed, FillerService.srcSizes(result))) {
            Set<String> redo = FillerService.smallestSrc(result, FillerService.REWRITE_COUNT);
            if (redo.isEmpty()) break;
            int target = FillerService.smallTarget(needed);
            Map<String, Integer> targets = new LinkedHashMap<>();
            redo.forEach(p -> targets.put(p, target));
            FillerDto fresh = FillerService.sanitized(FillerService.merge(calls.callParallel(Stage.FILLER, TaskPromptService.filler(false),
                    FillerService.inputs(bp, targets, "", redo, redo), FillerDto.class)), bp);
            result = FillerService.replaced(result, fresh, bp);
            sizeRewrites++;
        }
        return compilableFiller(result);
    }

    /** 필러(src 클래스)를 시작 코드, 생성 Main 과 함께 컴파일하다가 실패하면 다시 쓰는 최대 횟수 */
    static final int FILLER_COMPILE_REWRITES = 2;

    /**
     * 필러가 막 나온 같은 시도 안에서, 시작 코드와 필러를 생성 Main 과 함께 컴파일해 본다(produce-sorting: 필러 파일의 '\n\n' 문자 리터럴이 컴파일되지 않아
     * 시도 1, 2가 같은 실패를 되풀이했다. 시작 코드 컴파일 확인은 필러가 나오기 전이라 이 파일을 못 봤다).
     * 컴파일 오류에 이름이 나온 필러 파일만 오류 문구를 알려 다시 쓰고(최대 FILLER_COMPILE_REWRITES 번), 그래도 안 되면 뒤의 검사가 잡는다
     */
    private FillerDto compilableFiller(FillerDto first) {
        FillerDto result = first;
        if (code == null) return result;
        String main = mains.javaMain(commands());
        for (int i = 0; i < FILLER_COMPILE_REWRITES; i++) {
            String problem;
            try {
                List<FileDraft> classes = new ArrayList<>(code.files());
                classes.addAll(FillerService.devFiles(result).stream().filter(f -> f.path() != null && f.path().startsWith("src/") && f.path().endsWith(".java")).toList());
                OutputCaseService.Outputs r = OutputCaseService.run(runner, classes, List.of(), main, List.of(new OutputCaseDto("sample_0", "", false, "", "", null, null)));
                if (r.compiled()) return result;
                problem = r.compileProblem();
            } catch (RuntimeException e) {
                return result; // 실행기를 쓸 수 없으면 확인하지 못한 채 두고 뒤의 검사가 본다
            }
            Set<String> bad = FillerService.pathsNamedIn(result, problem);
            if (bad.isEmpty()) return result; // 오류가 필러 파일이 아니다: 시작 코드 쪽이라 이 단계가 풀 일이 아니다
            blueprintFixes.add("필러가 시작 코드와 함께 컴파일되지 않아 걸린 파일만 다시 씀: " + bad + " (" + problem + ")");
            Map<String, Integer> targets = new LinkedHashMap<>();
            FillerService.devFiles(result).stream().filter(f -> bad.contains(f.path())).forEach(f -> targets.put(f.path(), FillerService.lengthOf(f)));
            String note = "앞서 쓴 이 파일이 시작 코드와 함께 컴파일되지 않았습니다: " + problem
                    + ". 자바 문법을 지켜 같은 내용으로 다시 쓰세요(문자 리터럴 '' 안에는 글자 하나나 이스케이프 하나만, 줄바꿈 둘은 문자열 \"\\n\\n\"로).";
            FillerDto fresh = FillerService.sanitized(FillerService.merge(calls.callParallel(Stage.FILLER, TaskPromptService.filler(false),
                    FillerService.inputs(bp, targets, note, bad, bad), FillerDto.class)), bp);
            result = FillerService.replaced(result, fresh, bp);
        }
        return result;
    }

    /** 관련 적은 자료 단계에 줄 안내: 크기 검사는 단계 안에서 작은 필러만 다시 써서 풀므로(입력과 모순되지 않게) 뺀다 */
    private static String fillerFeedback(StageRouteService.Plan p) {
        if (p == null) return "";
        return StageRouteService.feedback(p.byStage().getOrDefault(Stage.FILLER, List.of()).stream().filter(c -> !FillerService.SIZE_CHECK.equals(c.name())).toList());
    }

    /** 필요한 묶음 파일 중 클래스 파일(src/…)의 글자 수들 */
    private List<Integer> neededSizes(Map<String, String> mats) {
        return MaterialGateService.bundle(bp.neededFiles()).stream().filter(p -> p.startsWith("src/") && mats.containsKey(p)).map(p -> mats.get(p).length()).toList();
    }

    /**
     * 필요한 클래스 전부가 src 클래스 중 가장 작은 k개이면(순위 기준, 허용 오차 1.15배) 실패: 관련 적은 자료 단계를 다시 돌린다.
     * 작은 필러를 SIZE_REWRITES 번 다시 쓰고도 걸리면 실패로 계속 돌리지 않고 경고로 내려 저장한다(report 에 남는다)
     */
    private GenCheckResultDto fillerSizes(Map<String, String> mats) {
        List<Integer> fillerSizes = FillerService.srcSizes(filler);
        List<Integer> needed = neededSizes(mats);
        if (FillerService.neededHiddenBySize(needed, fillerSizes)) {
            String why = FillerService.sizeProblem(needed, fillerSizes);
            if (sizeRewrites >= FillerService.SIZE_REWRITES) {
                return new GenCheckResultDto(FillerService.SIZE_CHECK, false, "작은 필러를 " + sizeRewrites + "번 다시 써도 걸려 경고로 저장합니다(검수 때 필요한 클래스 순위를 확인): " + why,
                        GenCheckResultDto.WARN);
            }
            return new GenCheckResultDto(FillerService.SIZE_CHECK, false, why);
        }
        return new GenCheckResultDto(FillerService.SIZE_CHECK, true, "필요한 클래스 파일 크기와 관련 적은 파일 크기가 겹칩니다.");
    }

    private static Map<String, String> materials(DevDraftDto d) {
        Map<String, String> m = new LinkedHashMap<>();
        for (var f : d.files()) m.put(f.path(), f.content() == null ? "" : f.content());
        return m;
    }

    // ---- 조립·검사 ----

    /**
     * 조립: 보이는 파일 = 클래스, Main(읽기 전용), NOTES.md, 관련 적은 자료, cases/sample_N.in·.out(읽기 전용), cases/my_1.in(빈 파일).
     * 숨김 = required·optional 사례 파일(hiddenTests 자리), 정답·오답·다른 풀이, answer.md. 요구사항 끝에 코드가 입출력 형식과 공개 예시를 붙인다
     */
    private DevDraftDto assemble(FillerDto withFiller) {
        DevAnswerDto a = new DevAnswerDto(answer.answer(), List.of(), answer.solution(), answer.altSolutions(), answer.wrongFixes());
        List<String> requirements = new ArrayList<>(writing.requirements());
        requirements.addAll(OutputCaseService.ioLines(commands(), bp.api(), cases));
        DevWritingDto shown = new DevWritingDto(writing.description(), requirements, writing.notes(), writing.taskFollowUp(), writing.artifacts(), writing.ticket());
        DevDraftDto base = TaskAssemblyService.dev(form, bp, shown, code, a, withFiller);
        List<FileDraft> visible = new ArrayList<>();
        visible.add(new FileDraft(OutputCaseService.JAVA_MAIN, mains.javaMain(commands())));
        visible.addAll(OutputCaseService.visibleFiles(cases));
        return base.withOutput(commands(), cases, visible, OutputCaseService.hiddenFiles(cases)).withTicket(TicketService.build(bp, bp.title(), writing));
    }

    /**
     * 작성 직후 게이트: 사실·예와 사례 근거 문장이 글에 그대로 있는지(작성 결과만 보는 검사)를 코드·정답 쪽을 만들기 전에 한 번 보고, 빠졌으면 작성만 한 번 다시 한다.
     * 한 번만 하고, 그래도 걸리면 마지막 검사가 잡는다
     */
    private void earlyWritingGate() {
        List<GenCheckResultDto> failed = List.of(TaskWritingService.factsCheck(bp, modelText(), String.join("\n", writing.requirements())),
                TaskWritingService.basisCheck(bp, modelText()), ArtifactService.writtenCheck(plan, bp, writing), TicketService.check(plan, bp, writing),
                OutputQualityService.idsInText(allWrittenText()), OutputQualityService.artifactDates(writing.artifactList()),
                OutputQualityService.hesitation(allWrittenText()), textCheck(),
                OutputQualityService.idShapeEarly(commands(), bp.api(), writing.artifactText())).stream().filter(GenCheckResultDto::needsRegeneration).toList();
        if (failed.isEmpty()) return;
        blueprintFixes.add("작성 직후 검사에 걸려 시작 코드·정답 쪽을 만들기 전에 작성만 다시 함: " + failed.stream().map(GenCheckResultDto::name).collect(java.util.stream.Collectors.joining(", ")));
        writing = write(TaskWritingService.writerFeedback(failed, modelText()) + qualityDetails(failed));
    }

    /** 글 깨짐 검사. ID 접두어는 보이는 글 밖(명령 목록, 사례 입력, 설계도)에서도 구한다(글에 단독 ID 가 없어도 숫자 뒤 ID 를 잡는다) */
    private GenCheckResultDto textCheck() {
        Set<String> known = new java.util.LinkedHashSet<>(TextIntegrityService.prefixesIn(StageCallService.json(cases), StageCallService.json(bp)));
        if (commands() != null) known.add(OutputIdService.prefixOf(commands()));
        return TextIntegrityService.check(Map.of("[작성]", allWrittenText() + "\n" + writing.taskFollowUp()), known);
    }

    /** 글 전체(요구사항, 설명, 업무 자료, 티켓): ID 검사에 쓴다 */
    private String allWrittenText() {
        return String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()) + "\n" + writing.notes() + "\n" + writing.artifactText() + "\n"
                + TicketService.draftText(writing.ticket());
    }

    /** 글 단계에 알릴 ID, 날짜 검사의 상세(걸린 낱말과 자료 이름이라 결함 정보가 아니다). writerFeedback 은 이 검사들의 상세를 싣지 않는다 */
    private static String qualityDetails(List<GenCheckResultDto> failed) {
        StringBuilder sb = new StringBuilder();
        for (GenCheckResultDto c : failed) {
            if (c.name().equals(OutputQualityService.ID_TEXT_CHECK) || c.name().equals(OutputQualityService.ID_SHAPE_CHECK) || c.name().equals(OutputQualityService.DATE_CHECK)
                    || c.name().equals(OutputQualityService.HESITATION_CHECK)) sb.append("\n- ").append(c.name()).append(" 상세: ").append(c.detail());
        }
        return sb.toString();
    }

    /** 단계 결과를 코드가 확인하는 검사. 테스트에 기대던 검사(예 표, 숨은 테스트 이름·틀·호출)는 출력 비교형에 없어 뺐다(사례 검사가 대신한다) */
    private List<GenCheckResultDto> preChecks(DevDraftDto draft) {
        List<String> problems = blueprintProblems(bp);
        List<GenCheckResultDto> out = new ArrayList<>();
        out.add(problems.isEmpty() ? new GenCheckResultDto(TaskPipelineService.BLUEPRINT_CHECK, true, "설계도에 결함·판단 지점·사실·명령 목록·사례 계획이 모두 있습니다.")
                : new GenCheckResultDto(TaskPipelineService.BLUEPRINT_CHECK, false, String.join(" / ", problems)));
        String instructions = String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements());
        out.add(TaskWritingService.factsCheck(bp, modelText(), String.join("\n", writing.requirements())));
        out.add(TaskWritingService.basisCheck(bp, modelText()));
        List<String> visible = new ArrayList<>(code.files().stream().map(FileDraft::path).toList());
        if (!writing.notes().isBlank()) visible.add("NOTES.md");
        writing.artifactList().forEach(a -> visible.add(a.path()));
        out.add(TaskWritingService.mentionedFilesCheck(instructions, visible));
        out.add(ArtifactService.writtenCheck(plan, bp, writing));
        out.add(TicketService.check(plan, bp, writing));
        String ticketText = TicketService.draftText(writing.ticket());
        out.add(TaskWritingService.genMetaCheck(instructions + "\n" + writing.notes() + "\n" + writing.artifactText() + "\n" + ticketText));
        List<String> requirementsAndAcceptance = new ArrayList<>(writing.requirements());
        if (writing.ticket() != null && writing.ticket().acceptance() != null) requirementsAndAcceptance.addAll(writing.ticket().acceptance());
        out.add(TaskWritingService.flawPointerCheck(bp, writing.description(), requirementsAndAcceptance));
        out.add(TaskWritingService.descriptionStyleCheck(writing.description()));
        out.add(TaskWritingService.featureLinesCheck(bp, writing.requirements()));
        Map<String, String> han = new LinkedHashMap<>();
        han.put("[설계도]", StageCallService.json(plan));
        han.put("[작성]", StageCallService.json(writing));
        han.put("[코드]", StageCallService.json(code));
        han.put("[정답]", StageCallService.json(answer));
        han.put("[사례]", StageCallService.json(cases));
        if (e6 && filler != null) han.put("[관련 적은 자료]", StageCallService.json(filler));
        out.add(TaskWritingService.hanCheck(han));
        out.add(textCheck());
        out.add(FeatureCheckService.check(bp, instructions, code.files()));
        out.add(OutputQualityService.caseOverlap(cases, writing.description(), writing.notes() + "\n" + writing.artifactText()));
        out.add(OutputQualityService.idsInCases(cases));
        out.add(OutputQualityService.idsInText(instructions + "\n" + writing.notes() + "\n" + writing.artifactText() + "\n" + ticketText));
        out.add(OutputQualityService.artifactDates(writing.artifactList()));
        GenCheckResultDto hesitation = OutputQualityService.hesitation(allWrittenText()); // 작성 직후 한 번 다시 쓴 뒤에도 남으면 경고로만 알린다
        out.add(new GenCheckResultDto(hesitation.name(), hesitation.ok(), hesitation.detail(), GenCheckResultDto.WARN));
        out.add(OutputQualityService.idShape(commands(), bp.api(), cases, writing.artifactText()));
        out.add(OutputQualityService.demos(cases, writing.description(), bp.facts()));
        out.add(OutputQualityService.artifactDemos(cases, writing.description(), writing.notes() + "\n" + writing.artifactText(), bp.facts()));
        out.add(OutputQualityService.rewrite(code.files(), answer.solution()));
        out.add(AnswerScopeService.check(bp, code.files(), answer.solution()));
        if (e6) {
            var mats = materials(draft);
            out.add(MaterialGateService.needed(bp, mats, limits));
            out.add(MaterialGateService.evidence(bp));
            out.add(MaterialGateService.confusing(bp));
            out.add(MaterialGateService.density(bp, mats));
            if (filler != null) { // 근거 점검에 걸려 관련 적은 자료를 아직 안 썼으면 자료 총량·필러 크기는 볼 수 없다(다시 만든 뒤에 본다)
                out.add(MaterialGateService.total(bp, mats, limits));
                out.add(fillerSizes(mats));
            }
        }
        return out;
    }

    /** 이 생성의 설계도 명령 목록·사례 계획(테스트에서 본다) */
    DevOutputBlueprintDto plan() {
        return plan;
    }
}
