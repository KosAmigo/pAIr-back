package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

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
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.entity.GenStep;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import com.pair.infra.sandbox.CodeRunner;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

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
        Set<Stage> s = EnumSet.noneOf(Stage.class);
        s.addAll(switch (c.name()) {
            case OutputCaseService.CASE_INPUT_CHECK, OutputQualityService.CASE_OVERLAP, OutputQualityService.ID_CASE_CHECK, BoundaryMutantService.CHECK -> EnumSet.of(Stage.CASES);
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
            bp = blueprint(p == null ? "" : StageRouteService.feedback(p.all()));
            filler = null; // 설계도가 바뀌었으니 앞 시도의 필러는 낡았다(근거 점검에 걸려 필러를 건너뛰어도 낡은 필러가 저장되거나 총량 검사에 쓰이지 않게)
        }
        if (st.contains(Stage.WRITING)) {
            onStep.accept(GenStepDto.of(GenStep.WRITING, TaskPipelineService.STEP_WRITING));
            List<GenCheckResultDto> writingFailed = restart ? List.of() : p.byStage().getOrDefault(Stage.WRITING, List.of());
            writing = write(restart ? "" : TaskWritingService.writerFeedback(writingFailed, modelText()) + qualityDetails(writingFailed));
            earlyWritingGate();
        }
        if (st.contains(Stage.CODE)) {
            onStep.accept(GenStepDto.of(GenStep.CODE, TaskPipelineService.STEP_CODE));
            code = writeCode(restart ? "" : StageRouteService.feedback(p.byStage().get(Stage.CODE)));
            sizeRewrites = 0; // 필요한 클래스 크기가 바뀌었으니 이전 필러 다시 쓰기는 새 크기에 맞춘 것이 아니다
        }
        if (st.contains(Stage.ANSWER)) {
            onStep.accept(GenStepDto.of(GenStep.ANSWER, TaskPipelineService.STEP_ANSWER));
            answer = answer(restart ? "" : StageRouteService.feedback(p.byStage().get(Stage.ANSWER)));
        }
        // 기대 출력은 정답·시작 코드·명령 목록에 달려 있어 그중 하나라도 다시 만들면 사례 단계도 다시 돈다(입력은 설계도·사례 단계가 다시 돌 때만 새로 쓴다)
        boolean casesRan = st.contains(Stage.CASES) || st.contains(Stage.CODE) || st.contains(Stage.ANSWER) || cases == null;
        if (casesRan) {
            onStep.accept(GenStepDto.of(GenStep.CASES, TaskPipelineService.STEP_CASES));
            List<GenCheckResultDto> inputFailed = p == null ? List.of() : p.byStage().getOrDefault(Stage.CASES, List.of()).stream()
                    .filter(c -> c.name().equals(OutputCaseService.CASE_INPUT_CHECK) || c.name().equals(OutputQualityService.CASE_OVERLAP)
                            || c.name().equals(OutputQualityService.ID_CASE_CHECK) || c.name().equals(BoundaryMutantService.CHECK)).toList();
            boolean onlyCases = st.contains(Stage.CASES) && !st.contains(Stage.CODE) && !st.contains(Stage.ANSWER); // 사례 단계부터 이어 만들기 등
            boolean rewrite = cases == null || st.contains(Stage.BLUEPRINT) || !inputFailed.isEmpty() || onlyCases;
            cases(rewrite, restart || inputFailed.isEmpty() ? "" : StageRouteService.feedback(inputFailed));
        }
        // 근거와 사례 판별 점검(테스트 근거 관문)을 관련 적은 자료를 쓰기 전에 돌린다: 걸리면 그 비싼 단계와 뒤의 관문 검사를 하지 않고 바로 다시 만든다
        if (casesRan || st.contains(Stage.WRITING) || st.contains(Stage.BLUEPRINT)) earlyBackingReview();
        boolean backingFailed = earlyBacking.stream().anyMatch(GenCheckResultDto::needsRegeneration);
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
    /** earlyBacking 이 통과했다: 마지막 관문 단계에서 같은 점검을 다시 하지 않는다 */
    private boolean backingChecked;

    @Override
    public boolean backingChecked() {
        return backingChecked;
    }

    /**
     * 근거 문장이 사례의 기대 결과를 정하는지(정답 규칙과 그럴듯한 오답 규칙을 가르는지) 모델이 보는 점검(REVIEW/BACKING)을 사례 단계 직후에 한 번 돈다.
     * 예전에는 관련 적은 자료와 답 노출 관문 뒤에서야 돌아, 설계도가 원인인 실패가 이미 만든 글, 정답, 사례, 자료를 모두 버리게 했다(7차 검토 carrier 시도 1).
     * 점검 호출이 실패하면 결과 없이 두고 마지막 관문이 다시 본다
     */
    private void earlyBackingReview() {
        backingChecked = false;
        earlyBacking = List.of();
        try {
            String input = TaskReviewService.devInput(TaskReviewService.Check.BACKING, form, bp, assemble(null));
            if (input == null) return;
            var found = new TaskReviewService(calls).run(TaskReviewService.Check.BACKING, Stage.REVIEW, input);
            List<GenCheckResultDto> out = new ArrayList<>();
            GenCheckResultDto gate = TaskReviewService.result(TaskReviewService.BACKING_GATE, found.violations());
            out.add(gate);
            found.violations().stream().filter(v -> !v.mustFix()).forEach(v -> out.add(new GenCheckResultDto(TaskGeneratorService.WARN_CHECK, false,
                    v.item() + " " + v.location() + ": " + TaskGeneratorService.clip(v.quote()) + " → " + v.fix(), GenCheckResultDto.WARN)));
            earlyBacking = out;
            backingChecked = gate.ok();
        } catch (RuntimeException e) {
            blueprintFixes.add("사례 단계 직후 테스트 근거 점검 호출 실패(마지막 관문이 다시 본다): " + e.getMessage());
        }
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
        backingChecked = false; // 글이 바뀌었으니 마지막 관문이 테스트 근거 점검을 다시 본다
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
        OutputBlueprintFixService.Fixed f = OutputBlueprintFixService.fix(o, form.minutes(), planNames, blueprintFixes);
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
        List<String> problems = new ArrayList<>(OutputCaseService.blueprintProblems(plan, b, form.minutes()));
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
        return new TaskReviewService(calls).outputBlueprintProblems(b, samplePlans());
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
        return new DevWritingDto(description, requirements, "", w.taskFollowUp() == null ? "" : w.taskFollowUp(), ArtifactService.sanitized(plan, w),
                TicketService.sanitized(plan, w.ticket()));
    }

    /** 모델이 쓴 글(코드가 붙인 입출력 형식 제외): 글 검사와 작성 단계 피드백에 쓴다 */
    private String modelText() {
        if (writing == null) return "";
        return String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()) + "\n" + writing.notes() + "\n" + writing.artifactText() + "\n" + TicketService.draftText(writing.ticket());
    }

    // ---- 3. 시작 코드 ----

    private DevCodeDto writeCode(String feedback) {
        String user = StageCallService.json(bp) + "\n\n[명령 목록]\n" + StageCallService.json(commands()) + "\n\n[공개 예시 계획]\n" + StageCallService.json(samplePlans())
                + (feedback.isEmpty() ? "" : "\n\n" + feedback) + LanguageRuleService.codeLine();
        int notesChars = writing == null ? TaskPromptService.ASSUMED_NOTES_CHARS : neededArtifactChars(writing);
        DevCodeDto c = calls.call(Stage.CODE, TaskPromptService.outputCode(TaskPromptService.outputDepth(form.minutes(), e6), e6, form.minutes(), notesChars), user, DevCodeDto.class);
        return new DevCodeDto(FeatureCheckService.withStubs(bp.api(), classesOnly(c.files())));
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
        List<DevDraftDto.AltSolution> alts = nz(a.altSolutions()).stream().filter(Objects::nonNull).map(x -> new DevDraftDto.AltSolution(x.note(), classesOnly(x.files()))).toList();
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
        List<GenCheckResultDto> found = new ArrayList<>();
        OutputCaseService.Outputs run = null;
        Map<String, String> bad = Map.of();
        String boundaryLeft = null;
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
            // M3: 다른 문제가 없을 때 경계 변형 오답이 required 를 모두 통과하는지 본다. 통과하면 필수 사례 하나를 경계 정각 값으로 다시 쓴다(끝까지 남으면 마지막 검사가 잡는다)
            boundaryLeft = null;
            if (problems.isEmpty()) {
                BoundaryMutantService.Mutant surviving = survivingMutant(current, run, main);
                if (surviving != null && round < CASE_REWRITES) problems.put(boundaryRedoName(current), BoundaryMutantService.feedback(surviving));
                else if (surviving != null) boundaryLeft = BoundaryMutantService.feedback(surviving);
            }
            if (problems.isEmpty() || round == CASE_REWRITES) break;
            List<OutputCaseDto> redo = current.stream().filter(c -> problems.containsKey(c.name())).toList();
            current = withIds(merge(current, writeInputs(redo, current, rewriteFeedback(redo, problems))));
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
            found.add(planMatch(current));
            found.add(listOrder(current, first));
            if (boundaryLeft != null) found.add(new GenCheckResultDto(BoundaryMutantService.CHECK, false, boundaryLeft));
        }
        found.add(startCompiles(main, current));
        cases = current;
        caseChecks = found;
    }

    /** 정답 출력의 목록 줄이 명령 목록의 order(이름순, 값 순)를 지키는지(순서는 요구사항에 코드가 적으므로 정답이 어기면 정답 쪽 문제) */
    private GenCheckResultDto listOrder(List<OutputCaseDto> list, OutputCaseService.Outputs run) {
        List<String> bad = OutputCaseService.orderRunProblems(commands(), list, run.outputs());
        return bad.isEmpty() ? new GenCheckResultDto(OutputCaseService.ORDER_CHECK, true, "목록 출력이 정한 순서(이름순, 값 순)와 같습니다.")
                : new GenCheckResultDto(OutputCaseService.ORDER_CHECK, false, String.join(" / ", bad) + ". 정답이 목록을 명령 목록의 order 대로 정렬해 돌려줘야 합니다");
    }

    /** 경계 변형 중 required 사례를 모두 통과하는 첫 번째(없으면 null). 컴파일되지 않는 변형은 건너뛴다 */
    private BoundaryMutantService.Mutant survivingMutant(List<OutputCaseDto> list, OutputCaseService.Outputs base, String main) {
        String text = String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()) + "\n" + writing.notes() + "\n" + writing.artifactText();
        List<OutputCaseDto> required = list.stream().filter(c -> OutputRunService.required(c.name()) && base.outputs().containsKey(c.name())).toList();
        if (required.isEmpty()) return null;
        for (var m : BoundaryMutantService.mutants(code.files(), answer.solution(), text)) {
            List<FileDraft> overlay = new ArrayList<>(answer.solution());
            overlay.removeIf(f -> f != null && m.path().equals(f.path()));
            overlay.add(new FileDraft(m.path(), m.content()));
            OutputCaseService.Outputs r = OutputCaseService.run(runner, code.files(), overlay, main, required);
            if (!r.compiled()) continue;
            boolean differs = required.stream().anyMatch(c -> !Objects.equals(base.outputs().get(c.name()), r.outputs().get(c.name())));
            if (!differs) return m;
        }
        return null;
    }

    /** 경계 사례로 다시 쓸 필수 사례: 결함을 겨누는 사례 중 마지막, 없으면 마지막 required */
    private static String boundaryRedoName(List<OutputCaseDto> list) {
        List<OutputCaseDto> required = list.stream().filter(c -> OutputRunService.required(c.name())).toList();
        return required.stream().filter(OutputCaseDto::targetsFlaw).reduce((a, b) -> b).orElse(required.getLast()).name();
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
                all.stream().filter(OutputCaseDto::sample).toList());
        if (!forbidden.isEmpty()) sb.append('\n').append(forbidden).append('\n');
        if (!feedback.isEmpty()) sb.append("\n\n").append(feedback);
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
                OutputQualityService.hesitation(allWrittenText())).stream().filter(GenCheckResultDto::needsRegeneration).toList();
        if (failed.isEmpty()) return;
        blueprintFixes.add("작성 직후 검사에 걸려 시작 코드·정답 쪽을 만들기 전에 작성만 다시 함: " + failed.stream().map(GenCheckResultDto::name).collect(java.util.stream.Collectors.joining(", ")));
        writing = write(TaskWritingService.writerFeedback(failed, modelText()) + qualityDetails(failed));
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
            if (c.name().equals(OutputQualityService.ID_TEXT_CHECK) || c.name().equals(OutputQualityService.DATE_CHECK)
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
            out.add(MaterialGateService.neededMin(bp, mats, limits));
            out.add(MaterialGateService.evidence(bp));
            out.add(MaterialGateService.confusing(bp));
            out.add(MaterialGateService.oneSentence(bp));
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
