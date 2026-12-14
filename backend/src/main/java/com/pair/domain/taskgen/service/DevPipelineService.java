package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevAnswerDto;
import com.pair.domain.taskgen.dto.DevCodeDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.FillerDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.entity.GenStep;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.TaskGenDevProperties;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.sandbox.CodeRunner;
import java.util.Objects;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import org.springframework.stereotype.Component;

import com.pair.domain.taskgen.service.TaskPipelineService.Stage;

/**
 * 개발(DEV) 과제 단계별 생성: 설계도 → 작성(결함을 모름) → 시작 코드(결함을 앎, 글 없음) → 정답 쪽(전부 앎) → 조립.
 * 실행 검사가 실패하면 그 검사를 낸 단계부터 다시 돌린다(설계 3·4장).
 */
@Component
public class DevPipelineService implements TaskPipelineService<DevDraftDto> {

    private static final Set<Stage> ALL = EnumSet.of(Stage.BLUEPRINT, Stage.WRITING, Stage.CODE, Stage.ANSWER);
    /** E6·M6(materialGate) 를 켜면 정답 쪽 뒤에 단계 4' 관련 적은 자료가 더 돈다 */
    private static final Set<Stage> ALL_E6 = EnumSet.of(Stage.BLUEPRINT, Stage.WRITING, Stage.CODE, Stage.ANSWER, Stage.FILLER);

    private final TaskGenAiService ai;
    private final TaskGenProperties props;
    /** 출력 비교형으로 만드는가(pair.taskgen.dev.output-mode). 켜져 있으면 runner·mains 로 Main 을 만들고 기대 출력을 실행해서 만든다 */
    private final boolean outputMode;
    private final CodeRunner runner;
    private final OutputMainService mains;

    /** 테스트형으로만 만든다(테스트용) */
    public DevPipelineService(TaskGenAiService ai, TaskGenProperties props) {
        this(ai, props, false, null, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DevPipelineService(TaskGenAiService ai, TaskGenProperties props, TaskGenDevProperties dev, TaskGenRunService run, OutputMainService mains) {
        this(ai, props, dev.outputMode(), run.runner(), mains);
    }

    DevPipelineService(TaskGenAiService ai, TaskGenProperties props, boolean outputMode, CodeRunner runner, OutputMainService mains) {
        this.ai = ai;
        this.props = props;
        this.outputMode = outputMode;
        this.runner = runner;
        this.mains = mains;
    }

    /** 개발 과제를 출력 비교형으로 만드는가 */
    public boolean outputMode() {
        return outputMode;
    }

    @Override
    public Run<DevDraftDto> start(TaskGenRequest form) {
        StageCallService calls = new StageCallService(ai, props, true);
        if (outputMode) return new DevOutputRunService(form, calls, props.materialGate(), runner, mains);
        return new DevRun(form, calls, props.materialGate());
    }

    /** 검사 이름 → 다시 돌릴 단계. 모르면 빈 집합 */
    static Set<Stage> owners(GenCheckResultDto c) {
        return owners(c, List.of());
    }

    /** fillerPaths: 단계 4' 가 만든 파일 경로. 실행·형식 검사가 이 파일을 가리키면 단계 4' 만 다시 돌린다(E6) */
    static Set<Stage> owners(GenCheckResultDto c, List<String> fillerPaths) {
        Set<Stage> gate = StageRouteService.gateOwners(c, false);
        if (gate != null) return gate;
        String n = TaskPipelineService.canonicalName(c.name()), d =c.detail() == null ? "" : c.detail();
        if (n.equals(TaskPipelineService.M6_TOTAL_CHECK)) return EnumSet.of(Stage.FILLER);
        if (!fillerPaths.isEmpty() && fillerPaths.stream().anyMatch(d::contains)
                && (n.equals(DevCheckService.START_PASSES) || n.equals(DevCheckService.HIDDEN_CATCHES) || n.equals(DevCheckService.SOLVED_PASSES)
                || n.equals(DevCheckService.WRONG_FIXES) || n.equals(DevCheckService.ALT_SOLUTIONS) || n.equals(DevCheckService.TIME)
                || n.equals(DevCheckService.NO_HINT) || n.equals(DevCheckService.FORMAT))) {
            return EnumSet.of(Stage.FILLER);
        }
        Set<Stage> given = StageRouteService.given(c);
        if (given != null) return given;
        if (n.equals(TaskPipelineService.MENTION_CHECK) || n.equals(TaskPipelineService.GEN_META_CHECK) || n.equals(TaskPipelineService.FLAW_POINTER_CHECK)) return EnumSet.of(Stage.WRITING);
        if (n.equals(DevCheckService.AMOUNT)) return EnumSet.of(Stage.CODE, Stage.ANSWER); // 정답이 고치는 양이 모자란 것: 시작 코드의 결함 크기와 정답을 다시 만든다
        if (n.equals(DevCheckService.FAKE_IMPL)) return EnumSet.of(Stage.BLUEPRINT);
        if (n.equals(DevCheckService.NO_HINT) || n.equals(DevCheckService.START_PASSES) || n.equals(TaskPipelineService.STUB_CHECK)) return EnumSet.of(Stage.CODE);
        if (n.equals(DevCheckService.HIDDEN_CATCHES) || n.equals(DevCheckService.SOLVED_PASSES) || n.equals(DevCheckService.WRONG_FIXES)
                || n.equals(DevCheckService.TIME) || n.equals(DevCheckService.ALT_SOLUTIONS)
                || n.equals(DevCheckService.HIDDEN_FLAW)) return EnumSet.of(Stage.ANSWER);
        if (n.equals(DevCheckService.JUDGMENT) || n.equals(TaskPipelineService.FACTS_CHECK) || n.equals(DevCheckService.FOLLOW_UP) || n.equals(TaskPipelineService.BASIS_CHECK)) return EnumSet.of(Stage.WRITING);
        if (n.equals(FeatureCheckService.NAME)) return EnumSet.of(Stage.WRITING);
        if (n.equals(TaskPipelineService.CASES_CHECK) || n.equals(TaskPipelineService.ADDED_CALLED_CHECK)) return EnumSet.of(Stage.ANSWER);
        if (n.equals(TaskPipelineService.BLUEPRINT_CHECK) || n.equals(TaskPipelineService.BLUEPRINT_SENTENCE_CHECK)) return EnumSet.of(Stage.BLUEPRINT);
        return EnumSet.noneOf(Stage.class);
    }

    /**
     * 설계도 단계만 돌린다(형식 검사·조기 점검과 그 재시도 포함).
     * 돌려준 Run 의 blueprint()·usage()·blueprintRetries() 로 결과를 본다. 글·코드·정답 단계는 돌지 않는다
     */
    Run<DevDraftDto> blueprintOnly(TaskGenRequest form) {
        DevRun run = new DevRun(form, new StageCallService(ai, props, true), props.materialGate());
        run.bp = run.blueprint("");
        return run;
    }

    /** 설계도 호출의 사용자 입력(첫 호출·형식 검사 재시도·다시 만들기 모두 같은 형식 줄을 쓴다) */
    static String blueprintInput(TaskGenRequest form, String notesFormat, String feedback) {
        return "제한 시간: " + form.minutes() + "분\n주제: " + form.topic() + "\n함정: " + form.trap() + NotesFormatService.blueprintLine(notesFormat)
                + (feedback.isEmpty() ? "" : "\n\n" + feedback);
    }

    /** 작성 호출의 사용자 입력: 설계도 사실 + 같은 NOTES.md 기록 형식 줄 */
    static String writingInput(BlueprintDto bp, int minutes, String notesFormat, String feedback) {
        return TaskWritingService.input(bp, false, minutes, feedback) + NotesFormatService.writingLine(notesFormat);
    }

    private static final class DevRun extends StagedRunService<DevDraftDto> {
        private DevWritingDto writing;
        private DevCodeDto code;
        private DevAnswerDto answer;
        private FillerDto filler;

        private final String notesFormat = NotesFormatService.pick(JobCallService.promptRandom());

        DevRun(TaskGenRequest form, StageCallService calls, boolean e6) {
            super(form, calls, e6);
        }

        private List<String> fillerPaths() {
            return FillerService.devFiles(filler).stream().map(DevDraftDto.FileDraft::path).toList();
        }

        @Override
        Set<Stage> allStages() {
            return e6 ? ALL_E6 : ALL;
        }

        @Override
        Function<GenCheckResultDto, Set<Stage>> owners() {
            List<String> fillers = fillerPaths();
            return c -> DevPipelineService.owners(c, fillers);
        }

        @Override
        Stage answerFollows() {
            return Stage.CODE;
        }

        @Override
        DevDraftDto execute(StageRouteService.Plan plan, Consumer<GenStepDto> onStep) {
            Set<Stage> st = stagesOf(plan);
            boolean restart = restarts(plan);
            if (st.contains(Stage.BLUEPRINT)) {
                onStep.accept(GenStepDto.of(GenStep.BLUEPRINT, STEP_BLUEPRINT));
                bp = blueprint(plan == null ? "" : StageRouteService.feedback(plan.all()));
            }
            if (st.contains(Stage.WRITING)) {
                onStep.accept(GenStepDto.of(GenStep.WRITING, STEP_WRITING));
                String fb = restart ? "" : TaskWritingService.writerFeedback(plan.byStage().get(Stage.WRITING), visibleText());
                writing = write(fb);
                earlyWritingGate();
            }
            if (st.contains(Stage.CODE)) {
                onStep.accept(GenStepDto.of(GenStep.CODE, STEP_CODE));
                code = writeCode(restart ? "" : StageRouteService.feedback(plan.byStage().get(Stage.CODE)));
            }
            if (st.contains(Stage.ANSWER)) {
                onStep.accept(GenStepDto.of(GenStep.ANSWER, STEP_ANSWER));
                answer = answer(restart ? "" : StageRouteService.feedback(plan.byStage().get(Stage.ANSWER)));
            }
            if (e6 && st.contains(Stage.FILLER)) {
                onStep.accept(GenStepDto.of(GenStep.FILLER, STEP_FILLER));
                filler = fill(restart ? "" : StageRouteService.feedback(plan.byStage().get(Stage.FILLER)));
            }
            return build();
        }

        private DevDraftDto build() {
            DevDraftDto draft = TaskAssemblyService.dev(form, bp, writing, code, answer, filler);
            checks = preChecks(draft);
            return draft;
        }

        /** 답 노출 문장만 고침: 설명, 요구사항, NOTES, 후속 질문에서 문장을 바꾼다 */
        @Override
        DevDraftDto replaceSentences(Map<String, String> fixes) {
            DevWritingDto w = writing;
            DevWritingDto nw = new DevWritingDto(GateSentenceFixService.replacedAll(w.description(), fixes), GateSentenceFixService.replacedAll(w.requirements(), fixes),
                    GateSentenceFixService.replaced(w.notes(), fixes), GateSentenceFixService.replaced(w.taskFollowUp(), fixes));
            if (nw.equals(w)) return null;
            writing = nw;
            return build();
        }

        /**
         * 작성 직후 게이트: 사실·예와 사례 근거 문장이 글에 그대로 있는지(작성 결과만 보는 검사)를 시작 코드·정답 쪽을 만들기 전에 한 번 보고, 빠졌으면 작성만 한 번 다시 한다.
         * 한 번만 하고, 그래도 걸리면 마지막 검사가 잡는다
         */
        private void earlyWritingGate() {
            List<GenCheckResultDto> failed = List.of(TaskWritingService.factsCheck(bp, visibleText(), String.join("\n", writing.requirements())),
                    TaskWritingService.basisCheck(bp, visibleText())).stream().filter(GenCheckResultDto::needsRegeneration).toList();
            if (failed.isEmpty()) return;
            blueprintFixes.add("작성 직후 검사에 걸려 시작 코드·정답 쪽을 만들기 전에 작성만 다시 함: " + failed.stream().map(GenCheckResultDto::name).collect(java.util.stream.Collectors.joining(", ")));
            writing = write(TaskWritingService.writerFeedback(failed, visibleText()));
        }

        /** E6·M6 단계 4': 결함을 모르는 싼 모델이 관련 적은 자료를 쓴다. 자료 전체가 맥락 한도의 1.7배가 되도록 파일당 분량을 알려 준다 */
        private FillerDto fill(String feedback) {
            if (bp.fillers().isEmpty()) return new FillerDto(List.of());
            int neededChars = MaterialGateService.bundleChars(materials(TaskAssemblyService.dev(form, bp, writing, code, answer, null)), bp.neededFiles());
            int per = MaterialGateService.perFillerChars(bp, neededChars, limits);
            FillerDto raw = FillerService.merge(calls.callParallel(Stage.FILLER, TaskPromptService.filler(false), FillerService.inputs(bp, per, feedback), FillerDto.class));
            return FillerService.sanitized(raw, bp);
        }

        /** 응시자가 첨부할 수 있는 파일(경로 → 글): 시작 코드, 공개 테스트, NOTES.md, 관련 적은 자료 */
        private static java.util.Map<String, String> materials(DevDraftDto d) {
            java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
            for (var f : d.files()) m.put(f.path(), f.content() == null ? "" : f.content());
            return m;
        }

        private BlueprintDto blueprint(String feedback) {
            String system = TaskPromptService.blueprint(false, form.minutes(), TaskPromptService.stageDepth(false, form.minutes(), e6), e6);
            String user = blueprintInput(form, notesFormat, feedback) + LanguageRuleService.blueprintLine();
            return blueprintWithRetries(system, user, com.pair.domain.taskgen.dto.DevBlueprintDto.class, java.util.function.UnaryOperator.identity(), com.pair.domain.taskgen.dto.DevBlueprintDto::toBlueprint, false);
        }

        @Override
        List<GenCheckResultDto> blueprintOnlyChecks(BlueprintDto b) {
            List<GenCheckResultDto> out = new ArrayList<>(List.of(ExampleLineService.shapeCheck(b), CaseCheckService.addedTraps(b)));
            if (e6) out.addAll(List.of(MaterialGateService.evidence(b), MaterialGateService.confusing(b)));
            return out;
        }

        /** 설계도 코드 검사 + (E6·M6 켜짐) 필요한 묶음·관련 적은 자료 목록 검사 */
        @Override
        List<String> blueprintProblems(BlueprintDto b) {
            List<String> problems = new ArrayList<>(BlueprintService.problems(b, false));
            if (e6) problems.addAll(BlueprintService.materialProblems(b, false, form.minutes()));
            return problems;
        }

        private DevWritingDto write(String feedback) {
            DevWritingDto w = calls.call(Stage.WRITING, TaskPromptService.WRITING_DEV, writingInput(bp, form.minutes(), notesFormat, feedback) + LanguageRuleService.writingLine(), DevWritingDto.class);
            // 예시 줄은 작성 모델이 아니라 코드가 설계도에서 만들어 붙인다(Q7): 모델이 쓴 예 줄은 빼고 함수별 표 줄을 만들 기능 줄 뒤에 넣는다
            List<String> requirements = ExampleLineService.withExamples(bp, nz(w.requirements()));
            List<String> description = ExampleLineService.descriptionWithoutExamples(bp, TaskWritingService.withoutRequirementLines(nz(w.description()), requirements));
            return new DevWritingDto(description, requirements, w.notes() == null ? "" : w.notes(), w.taskFollowUp() == null ? "" : w.taskFollowUp());
        }

        private DevCodeDto writeCode(String feedback) {
            String user = StageCallService.json(bp) + (feedback.isEmpty() ? "" : "\n\n" + feedback) + LanguageRuleService.codeLine();
            int notesChars = writing == null || writing.notes() == null ? TaskPromptService.ASSUMED_NOTES_CHARS : writing.notes().length();
            DevCodeDto c = calls.call(Stage.CODE, TaskPromptService.code(TaskPromptService.stageDepth(false, form.minutes(), e6), e6, form.minutes(), notesChars), user, DevCodeDto.class);
            return new DevCodeDto(FeatureCheckService.withStubs(bp.api(), nz(c.files())));
        }

        private DevAnswerDto answer(String feedback) {
            StringBuilder sb = new StringBuilder("설계도:\n").append(StageCallService.json(BlueprintService.withoutFacts(bp)));
            sb.append("\n\n[응시자에게 보이는 글]\n").append(visibleText());
            for (var f : code.files()) sb.append("\n[파일 ").append(f.path()).append("]\n").append(f.content()).append('\n');
            if (!writing.notes().isBlank()) sb.append("\n[파일 NOTES.md]\n").append(writing.notes()).append('\n');
            if (!feedback.isEmpty()) sb.append("\n\n").append(feedback);
            DevAnswerDto a = calls.call(Stage.ANSWER, TaskPromptService.answerDev(form.minutes()), sb.toString(), DevAnswerDto.class);
            // 다른 풀이·오답은 src/ 아래 바뀐 파일만 쓴다(NOTES.md 같은 다른 파일이 섞이면 경로 오류가 난다)
            List<DevDraftDto.AltSolution> alts = nz(a.altSolutions()).stream().filter(Objects::nonNull)
                    .map(x -> new DevDraftDto.AltSolution(x.note(), srcOnly(x.files()))).toList();
            List<DevDraftDto.WrongFix> wrongs = nz(a.wrongFixes()).stream().filter(Objects::nonNull)
                    .map(x -> new DevDraftDto.WrongFix(x.reason(), srcOnly(x.files()))).toList();
            return new DevAnswerDto(a.answer(), nz(a.hiddenTests()), nz(a.solution()), alts, wrongs);
        }

        private String visibleText() {
            if (writing == null) return "";
            return String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()) + "\n" + writing.notes();
        }

        private List<GenCheckResultDto> preChecks(DevDraftDto draft) {
            List<String> problems = blueprintProblems(bp);
            List<GenCheckResultDto> out = new ArrayList<>();
            out.add(problems.isEmpty() ? new GenCheckResultDto(BLUEPRINT_CHECK, true, "설계도에 결함·판단 지점·사실·예가 모두 있습니다.")
                    : new GenCheckResultDto(BLUEPRINT_CHECK, false, String.join(" / ", problems)));
            out.add(TaskWritingService.factsCheck(bp, visibleText(), String.join("\n", writing.requirements())));
            out.add(CaseCheckService.dev(bp, answer.hiddenTests()));
            out.add(TaskWritingService.basisCheck(bp, visibleText()));
            java.util.List<String> visible = new ArrayList<>(code.files().stream().map(DevDraftDto.FileDraft::path).toList());
            if (!writing.notes().isBlank()) visible.add("NOTES.md");
            out.add(TaskWritingService.mentionedFilesCheck(String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()), visible));
            out.add(TaskWritingService.genMetaCheck(String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()) + "\n" + writing.notes()));
            out.add(TaskWritingService.flawPointerCheck(bp, writing.description(), writing.requirements()));
            out.add(TaskWritingService.descriptionStyleCheck(writing.description()));
            out.add(TaskWritingService.featureLinesCheck(bp, writing.requirements()));
            out.add(ExampleLineService.shapeCheck(bp));
            out.add(CaseCheckService.stubs(bp, code.files())); // 틀이 없으면 숨은 테스트가 컴파일되지 않으니 이 검사가 먼저 시작 코드 단계를 가리킨다
            out.add(CaseCheckService.addedCalled(bp, answer.hiddenTests()));
            out.add(CaseCheckService.addedTraps(bp));
            StringBuilder others = new StringBuilder(String.join("\n", writing.description())).append('\n').append(String.join("\n", writing.requirements()));
            code.files().forEach(f -> others.append('\n').append(f.content()));
            out.add(CaseCheckService.notesOnlyFormats(answer.hiddenTests(), writing.notes(), others.toString()));
            java.util.Map<String, String> han = new java.util.LinkedHashMap<>();
            han.put("[설계도]", StageCallService.json(bp));
            han.put("[작성]", StageCallService.json(writing));
            han.put("[코드]", StageCallService.json(code));
            han.put("[정답]", StageCallService.json(answer));
            if (e6 && filler != null) han.put("[관련 적은 자료]", StageCallService.json(filler));
            out.add(TaskWritingService.hanCheck(han));
            out.add(TextIntegrityService.check(java.util.Map.of("[작성]", visibleText() + "\n" + writing.taskFollowUp()), TextIntegrityService.prefixesIn(StageCallService.json(bp))));
            out.add(FeatureCheckService.check(bp, String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()), code.files()));
            if (e6) {
                var mats = materials(draft);
                out.add(MaterialGateService.needed(bp, mats, limits));
                out.add(MaterialGateService.evidence(bp));
                out.add(MaterialGateService.confusing(bp));
                out.add(MaterialGateService.total(bp, mats, limits));
            }
            return out;
        }

    }

    private static List<DevDraftDto.FileDraft> srcOnly(List<DevDraftDto.FileDraft> files) {
        return nz(files).stream().filter(f -> f != null && f.path() != null && f.path().startsWith("src/")).toList();
    }

}
