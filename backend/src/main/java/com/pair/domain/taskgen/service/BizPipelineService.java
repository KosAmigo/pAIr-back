package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;
import com.pair.domain.taskgen.dto.BizAnswerDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BizWritingDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.FillerDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.entity.GenStep;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.TaskGenProperties;
import java.util.Objects;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import com.pair.domain.taskgen.service.TaskPipelineService.Stage;

/**
 * 비개발(BIZ) 과제 단계별 생성: 설계도(숫자표 포함) → 작성(결함을 모름, CSV 는 숫자표에서 코드가 만듦) → 문항 글(결함을 모름) → 정답 쪽(정답 키만) → 조립.
 * 숫자표 대조(M1)는 코드가 한다. 실패한 검사를 낸 단계만 다시 돌린다(설계 5장).
 */
@Component
@RequiredArgsConstructor
public class BizPipelineService implements TaskPipelineService<BizDraftDto> {

    private static final Set<Stage> ALL = EnumSet.of(Stage.BLUEPRINT, Stage.WRITING, Stage.QUESTIONS, Stage.ANSWER);
    /** E6·M6(materialGate) 를 켜면 정답 쪽 뒤에 단계 4' 관련 적은 자료가 더 돈다 */
    private static final Set<Stage> ALL_E6 = EnumSet.of(Stage.BLUEPRINT, Stage.WRITING, Stage.QUESTIONS, Stage.ANSWER, Stage.FILLER);

    private final TaskGenAiService ai;
    private final TaskGenProperties props;

    @Override
    public Run<BizDraftDto> start(TaskGenRequest form) {
        return new BizRun(form, new StageCallService(ai, props, false), props.materialGate());
    }

    /** 다시 돌릴 단계: 관문 → 결과에 담긴 단계 → 검사 이름 표. 모르면 빈 집합 */
    static Set<Stage> owners(GenCheckResultDto c) {
        Set<Stage> gate = StageRouteService.gateOwners(c, true);
        if (gate != null) return gate;
        Set<Stage> given = StageRouteService.given(c);
        if (given != null) return given;
        String n = c.name();
        if (n.equals(TaskPipelineService.BLUEPRINT_SENTENCE_CHECK)) return EnumSet.of(Stage.BLUEPRINT);
        if (n.equals(TaskPipelineService.M6_TOTAL_CHECK)) return EnumSet.of(Stage.FILLER);
        if (n.equals(BizCheckService.SOLVE)) return EnumSet.of(Stage.WRITING);
        if (n.equals(BizCheckService.CALC_NUMBERS) || n.equals(BizSoloSolveService.NO_DATA_NAME)) return EnumSet.of(Stage.WRITING);
        if (n.equals(BizCheckService.CALC) || n.equals(BizCheckService.SOURCES) || n.equals(BizCheckService.WRONG_ANSWERS)
                || n.equals(BizCheckService.HIDDEN_FLAW) || n.equals(BizCheckService.TRAP_QUESTION)) return EnumSet.of(Stage.ANSWER);
        if (n.equals(TaskPipelineService.MENTION_CHECK) || n.equals(TaskPipelineService.FILLER_CHECK) || n.equals(TaskPipelineService.GEN_META_CHECK)) return EnumSet.of(Stage.WRITING);
        if (n.equals(TaskWritingService.CIRCULAR_CHECK)) return EnumSet.of(Stage.WRITING);
        if (n.equals(DocKindService.CHECK) || n.equals(DocKindService.VOICE_CHECK) || n.equals(BizCheckService.SHAPE)) return EnumSet.of(Stage.WRITING);
        if (n.equals(TaskPipelineService.FLAW_POINTER_CHECK)) return EnumSet.of(Stage.WRITING);
        if (n.equals(BizCheckService.FOLLOW_UP) || n.equals(TaskPipelineService.DUPLICATE_CHECK) || n.equals(TaskPipelineService.META_CHECK)) return EnumSet.of(Stage.WRITING);
        if (n.equals(BizCheckService.TRAP) || n.equals(BizCheckService.LEAK) || n.equals(BizCheckService.JUDGMENT) || n.equals(TaskPipelineService.FACTS_CHECK)
                || n.equals(TaskPipelineService.BASIS_CHECK) || n.equals(BizNumbersService.NAME)) return EnumSet.of(Stage.WRITING);
        if (n.equals(BizQuestionService.CHECK) || n.equals(TaskPipelineService.CHOICE_CHECK)) return EnumSet.of(Stage.QUESTIONS);
        if (n.equals(TaskPipelineService.SOURCE_PATH_CHECK)) return EnumSet.of(Stage.ANSWER);
        return EnumSet.noneOf(Stage.class);
    }

    /**
     * 응시 화면이 PDF 를 첨부할 때 AI 에게 보내는 글과 같은 모양(TaskMaterialService.attachForAttempt: 쪽마다 "--- n쪽 ---" 머리 + 쪽 글,
     * 쪽 글은 저장된 document_pages 그대로). M6 글자 수를 실제 첨부와 같게 센다
     */
    static String attachedText(List<String> pages) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < pages.size(); i++) text.append("--- ").append(i + 1).append("쪽 ---\n").append(pages.get(i)).append('\n');
        return text.toString().strip();
    }

    private static final class BizRun extends StagedRunService<BizDraftDto> {
        private BizWritingDto writing;
        private BizQuestionsDto questions;
        private BizAnswerDto answer;
        private FillerDto filler;
        private boolean fillerSent;

        BizRun(TaskGenRequest form, StageCallService calls, boolean e6) {
            super(form, calls, e6);
        }

        @Override
        Set<Stage> allStages() {
            return e6 ? ALL_E6 : ALL;
        }

        @Override
        Function<GenCheckResultDto, Set<Stage>> owners() {
            return BizPipelineService::owners;
        }

        @Override
        Stage answerFollows() {
            return Stage.WRITING;
        }

        @Override
        BizDraftDto execute(StageRouteService.Plan plan, Consumer<GenStepDto> onStep) {
            Set<Stage> st = stagesOf(plan);
            boolean restart = restarts(plan);
            if (st.contains(Stage.BLUEPRINT)) {
                onStep.accept(GenStepDto.of(GenStep.BLUEPRINT, STEP_BLUEPRINT));
                bp = blueprint(plan == null ? "" : StageRouteService.feedback(plan.all()));
            }
            // 관련 적은 자료는 설계도만 있으면 쓸 수 있다: 작성·문항·정답 쪽과 동시에 돌려 가장 느린 단계를 겹친다.
            // 필요한 묶음 글자 수는 아직 모르므로 한도의 55%(관문 40~70% 한가운데)로 어림해 파일 분량을 정한다. 어림이 맞으면 자료 전체는 한도의 약 1.55~1.85배라 관문(1.5배)을 넘는다
            java.util.concurrent.CompletableFuture<FillerDto> fillerJob = null;
            if (e6 && st.contains(Stage.FILLER)) {
                onStep.accept(GenStepDto.of(GenStep.FILLER, STEP_FILLER));
                List<GenCheckResultDto> fillerFailed = restart || st.contains(Stage.BLUEPRINT) ? List.of() : nz(plan.byStage().get(Stage.FILLER));
                String fillerFeedback = restart ? "" : StageRouteService.feedback(plan.byStage().get(Stage.FILLER));
                int guess = (int) Math.round(limits.contextChars() * MaterialGateService.NEEDED_TARGET_RATIO);
                fillerJob = java.util.concurrent.CompletableFuture.supplyAsync(() -> fill(fillerFeedback, guess, fillerFailed), r -> Thread.ofVirtual().start(r));
            }
            if (st.contains(Stage.WRITING)) {
                onStep.accept(GenStepDto.of(GenStep.WRITING, STEP_WRITING));
                writing = write(restart ? "" : TaskWritingService.writerFeedback(plan.byStage().get(Stage.WRITING), visibleText()));
                List<String> filler = fillerNarration();
                if (!fillerSent && !filler.isEmpty()) {
                    fillerSent = true;
                    writing = rewriteDocs(TaskWritingService.fillerFeedback(filler), filler);
                }
            }
            if (st.contains(Stage.QUESTIONS)) {
                onStep.accept(GenStepDto.of(GenStep.QUESTIONS, STEP_QUESTIONS));
                String qFeedback = restart ? "" : TaskWritingService.writerFeedback(plan.byStage().get(Stage.QUESTIONS), questionsText());
                if (!qFeedback.isEmpty() && !questionsText().isEmpty()) qFeedback += "\n직전 문항 원문(같은 문구를 되풀이하지 말고 표현을 바꿔 다시 쓴다):\n" + questionsText();
                questions = questions(qFeedback);
            }
            if (st.contains(Stage.ANSWER)) {
                onStep.accept(GenStepDto.of(GenStep.ANSWER, STEP_ANSWER));
                answer = answer(restart ? "" : StageRouteService.feedback(plan.byStage().get(Stage.ANSWER)));
            }
            if (fillerJob != null) {
                try {
                    filler = fillerJob.join();
                } catch (java.util.concurrent.CompletionException e) {
                    if (e.getCause() instanceof RuntimeException re) throw re;
                    throw e;
                }
            }
            List<BizDraftDto.QuestionDraft> assembled = BizQuestionService.assemble(bp, questions, answer);
            BizDraftDto draft = TaskAssemblyService.biz(form, bp, writing, assembled, answer, filler);
            checks = preChecks(assembled, draft);
            return draft;
        }

        /** E6·M6 단계 4': 결함을 모르는 싼 모델이 관련 적은 문서·CSV 를 쓴다. 자료 전체가 맥락 한도의 1.7배가 되도록 파일당 분량을 알려 준다 */
        private FillerDto fill(String feedback, int neededChars, List<GenCheckResultDto> failed) {
            if (bp.fillers().isEmpty()) return new FillerDto(List.of());
            var chars = MaterialGateService.bizFillerChars(bp, neededChars, limits);
            // 다시 쓸 때는 걸린 문서만 쓰고 나머지는 이전 것을 그대로 둔다(걸린 문서를 못 찾으면 전부)
            Set<String> only = filler == null || failed.isEmpty() ? Set.of() : FillerService.flaggedPaths(filler, failed);
            FillerDto raw = FillerService.merge(calls.callParallel(Stage.FILLER, TaskPromptService.filler(true), FillerService.inputs(bp, chars, feedback, only.isEmpty() ? null : only), FillerDto.class));
            FillerDto fresh = FillerService.tablesTrimmed(FillerService.sanitized(raw, bp)); // 표 줄이 많으면 다시 쓰지 않고 코드로 줄인다
            return only.isEmpty() ? fresh : FillerService.replaced(filler, fresh, bp);
        }

        /** 응시자가 첨부할 수 있는 파일(경로 → 글): 문서(응시 화면 첨부와 같은 글), CSV */
        private static java.util.Map<String, String> materials(BizDraftDto d) {
            java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
            for (var doc : d.documents()) m.put(doc.path(), attachedText(doc.pages()));
            for (var f : d.csvFiles()) m.put(f.path(), f.content() == null ? "" : f.content());
            return m;
        }

        /** 설계도 코드 검사 + (E6·M6 켜짐) 필요한 묶음·관련 적은 자료 목록 검사 */
        @Override
        List<String> blueprintProblems(BlueprintDto b) {
            List<String> problems = new ArrayList<>(BlueprintService.problems(b, true));
            if (e6) problems.addAll(BlueprintService.materialProblems(b, true, form.minutes()));
            problems.addAll(BizBlueprintService.qualityProblems(b, form.minutes(), form.trap()));
            return problems;
        }

        private BlueprintDto blueprint(String feedback) {
            String system = TaskPromptService.blueprint(true, form.minutes(), TaskPromptService.stageDepth(true, form.minutes(), e6), e6);
            String user = "제한 시간: " + form.minutes() + "분\n주제: " + form.topic() + "\n함정: " + form.trap() + (feedback.isEmpty() ? "" : "\n\n" + feedback);
            return blueprintWithRetries(system, user, com.pair.domain.taskgen.dto.BizBlueprintDto.class, java.util.function.UnaryOperator.identity(), com.pair.domain.taskgen.dto.BizBlueprintDto::toBlueprint, true);
        }

        /**
         * BIZ 작성: 문서마다 따로 동시에 부르고(그 문서 자리의 사실만 준다), 그다음 요청 글(설명·요구사항·후속 질문)을 부른다.
         * 문서 사이 숫자·문장 겹침은 결정적 검사(자료 숫자가 숫자표와 같음, 같은 문장 한 번)가 본다
         */
        private BizWritingDto write(String feedback) {
            List<String> docInputs = bp.docs().stream().map(d -> TaskWritingService.bizDocInput(bp, d, form.minutes(), feedback, DOC_CALL_MARK)).toList();
            List<BizWritingDto> parts = docInputs.isEmpty() ? List.of()
                    : calls.callParallel(Stage.WRITING, TaskPromptService.writingBizDoc(form.minutes(), e6, docInputs.size(), TaskWritingService.csvChars(bp)), docInputs, BizWritingDto.class);
            BizWritingDto brief = calls.call(Stage.WRITING, TaskPromptService.WRITING_BIZ_BRIEF, TaskWritingService.bizBriefInput(bp, form.minutes(), feedback), BizWritingDto.class);
            List<BizDraftDto.DocDraft> docs = new ArrayList<>();
            for (int i = 0; i < parts.size(); i++) {
                String path = bp.docs().get(i).path();
                List<BizDraftDto.DocDraft> got = parts.get(i) == null ? List.of() : nz(parts.get(i).documents());
                got.stream().filter(d -> d != null && path.equals(d.path())).findFirst().or(() -> got.stream().filter(Objects::nonNull).findFirst())
                        .ifPresent(d -> docs.add(new BizDraftDto.DocDraft(path, DocKindService.withHead(DocKindService.assign(bp.docs()).get(path), path, nz(d.pages()), DocKindService.cast(bp)))));
            }
            return new BizWritingDto(nz(brief.description()), nz(brief.requirements()), docs, brief.taskFollowUp() == null ? "" : brief.taskFollowUp());
        }

        /** 문장(sentences) 중 하나라도 든 문서만 문서별 호출로 다시 쓰고, 나머지 문서와 요청 글은 그대로 둔다 */
        private BizWritingDto rewriteDocs(String feedback, List<String> sentences) {
            List<Integer> idx = new ArrayList<>();
            for (int i = 0; i < bp.docs().size(); i++) {
                String path = bp.docs().get(i).path();
                String text = writing.documents().stream().filter(d -> path.equals(d.path())).flatMap(d -> d.pages().stream()).reduce("", (a, b) -> a + "\n" + b);
                if (sentences.stream().anyMatch(s -> s != null && !s.isBlank() && text.contains(s.strip()))) idx.add(i);
            }
            if (idx.isEmpty()) for (int i = 0; i < bp.docs().size(); i++) idx.add(i);
            List<String> inputs = idx.stream().map(i -> TaskWritingService.bizDocInput(bp, bp.docs().get(i), form.minutes(), feedback, DOC_CALL_MARK)).toList();
            List<BizWritingDto> parts = calls.callParallel(Stage.WRITING, TaskPromptService.writingBizDoc(form.minutes(), e6, bp.docs().size(), TaskWritingService.csvChars(bp)), inputs, BizWritingDto.class);
            java.util.Map<String, BizDraftDto.DocDraft> byPath = new java.util.LinkedHashMap<>();
            writing.documents().forEach(d -> byPath.put(d.path(), d));
            for (int k = 0; k < idx.size(); k++) {
                String path = bp.docs().get(idx.get(k)).path();
                List<BizDraftDto.DocDraft> got = parts.get(k) == null ? List.of() : nz(parts.get(k).documents());
                got.stream().filter(d -> d != null && path.equals(d.path())).findFirst().or(() -> got.stream().filter(Objects::nonNull).findFirst())
                        .ifPresent(d -> byPath.put(path, new BizDraftDto.DocDraft(path, DocKindService.withHead(DocKindService.assign(bp.docs()).get(path), path, nz(d.pages()), DocKindService.cast(bp)))));
            }
            return new BizWritingDto(writing.description(), writing.requirements(), new ArrayList<>(byPath.values()), writing.taskFollowUp());
        }

        private List<String> fillerNarration() {
            StringBuilder sb = new StringBuilder();
            writing.documents().forEach(d -> d.pages().forEach(p -> sb.append(p).append('\n')));
            return TaskWritingService.repeatedFiller(sb.toString());
        }

        private BizQuestionsDto questions(String feedback) {
            BizQuestionsDto q = calls.call(Stage.QUESTIONS, TaskPromptService.QUESTIONS_BIZ, BizQuestionService.input(bp, visibleText(), feedback), BizQuestionsDto.class);
            return new BizQuestionsDto(nz(q.questions()));
        }

        private BizAnswerDto answer(String feedback) {
            StringBuilder sb = new StringBuilder("설계도:\n").append(StageCallService.json(BlueprintService.withoutFacts(bp)));
            sb.append("\n\n[응시자에게 보이는 글]\n").append(String.join("\n", writing.description())).append('\n').append(String.join("\n", writing.requirements()));
            for (var d : writing.documents()) {
                sb.append("\n[문서 ").append(d.path()).append("]\n");
                for (int i = 0; i < d.pages().size(); i++) sb.append("(").append(i + 1).append("쪽) ").append(d.pages().get(i)).append('\n');
            }
            for (var f : BizNumbersService.csvFiles(bp)) sb.append("\n[CSV ").append(f.path()).append("]\n").append(f.content());
            sb.append("\n\n[문항 글]\n").append(questionsText());
            if (!feedback.isEmpty()) sb.append("\n\n").append(feedback);
            BizAnswerDto a = calls.call(Stage.ANSWER, TaskPromptService.answerBiz(TaskPromptService.stageDepth(true, form.minutes(), e6)), sb.toString(), BizAnswerDto.class);
            return new BizAnswerDto(a.checklist(), nz(a.keys()));
        }

        private String questionsText() {
            if (questions == null) return "";
            StringBuilder sb = new StringBuilder();
            for (var q : nz(questions.questions())) {
                sb.append(q.id()).append(". ").append(q.content()).append('\n');
                nz(q.choices()).forEach(c -> sb.append("  - ").append(c).append('\n'));
            }
            return sb.toString();
        }

        private String visibleText() {
            if (writing == null) return "";
            StringBuilder sb = new StringBuilder(String.join("\n", writing.description())).append('\n').append(String.join("\n", writing.requirements()));
            writing.documents().forEach(d -> d.pages().forEach(p -> sb.append('\n').append(p)));
            return sb.toString();
        }

        private List<GenCheckResultDto> preChecks(List<BizDraftDto.QuestionDraft> assembled, BizDraftDto draft) {
            List<String> problems = blueprintProblems(bp);
            List<GenCheckResultDto> out = new ArrayList<>();
            out.add(problems.isEmpty() ? new GenCheckResultDto(BLUEPRINT_CHECK, true, "설계도와 숫자표가 정합합니다.")
                    : new GenCheckResultDto(BLUEPRINT_CHECK, false, String.join(" / ", problems)));
            out.add(DocKindService.check(bp, writing.documents()));
            out.add(DocKindService.voiceCheck(bp, writing.documents()));
            out.add(CompanyRosterService.check(bp, writing.documents()));
            out.add(BizCheckService.shapeCheck(bp, writing.documents()));
            out.add(TaskWritingService.factsCheck(bp, visibleText(), ""));
            out.add(TaskWritingService.basisCheck(bp, visibleText()));
            List<String> pages = new ArrayList<>();
            writing.documents().forEach(doc -> doc.pages().forEach(pg -> pages.add(PdfMarkdownService.plain(pg))));
            out.add(TaskWritingService.duplicateCheck(pages, String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()), bp));
            StringBuilder docText = new StringBuilder();
            writing.documents().forEach(d -> d.pages().forEach(p -> docText.append(PdfMarkdownService.plain(p)).append('\n')));
            out.add(TaskWritingService.metaCheck(docText.toString()));
            out.add(TaskWritingService.fillerCheck(docText.toString()));
            out.add(TaskWritingService.circularCheck(writing.documents().stream().map(doc -> doc.pages().stream().map(PdfMarkdownService::plain).collect(java.util.stream.Collectors.joining("\n"))).toList()));
            if (filler != null) {
                List<String> fillerTexts = FillerService.bizDocs(filler, bp).stream()
                        .map(doc -> doc.pages().stream().map(PdfMarkdownService::plain).collect(java.util.stream.Collectors.joining("\n"))).toList();
                var fillerDocs = FillerService.bizDocs(filler, bp);
                if (!fillerDocs.isEmpty()) out.add(forFiller(BizCheckService.shapeCheck(fillerDocs, p -> FillerService.kindOf(bp, p))));
                if (!fillerTexts.isEmpty()) {
                    out.add(forFiller(TaskWritingService.fillerCheck(String.join("\n", fillerTexts))));
                    out.add(forFiller(TaskWritingService.circularCheck(fillerTexts)));
                }
            }
            out.add(TaskWritingService.genMetaCheck(String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()) + "\n" + docText));
            java.util.List<String> visible = new ArrayList<>();
            writing.documents().forEach(doc -> visible.add(doc.path()));
            BizNumbersService.csvFiles(bp).forEach(f -> visible.add(f.path()));
            visible.add(PLAN_FILE); // 기획안 틀은 저장할 때 만들어져 응시자에게 보인다
            if (filler != null) filler.files().forEach(f -> visible.add(f.path()));
            out.add(TaskWritingService.bizMaterialPointerCheck(bp, writing.description(), writing.requirements(),
                    questions == null ? List.of() : nz(questions.questions()).stream().map(q -> q == null || q.content() == null ? "" : q.content()).toList()));
            out.add(TaskWritingService.mentionedFilesCheck(String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()), visible));
            java.util.Map<String, String> han = new java.util.LinkedHashMap<>();
            han.put("[설계도]", StageCallService.json(bp));
            han.put("[작성]", StageCallService.json(writing));
            han.put("[문항]", StageCallService.json(questions));
            han.put("[정답]", StageCallService.json(answer));
            if (e6 && filler != null) han.put("[관련 적은 자료]", StageCallService.json(filler));
            out.add(TaskWritingService.hanCheck(han));
            out.add(BizNumbersService.documentsCheck(bp, writing.documents()));
            out.add(BizQuestionService.check(bp, questions));
            out.add(AnswerChoiceService.check(assembled));
            List<String> badSources = TaskAssemblyService.bizSourceProblems(bp, writing, assembled);
            out.add(badSources.isEmpty() ? new GenCheckResultDto(SOURCE_PATH_CHECK, true, "문항 근거 경로가 모두 실제 자료입니다.")
                    : new GenCheckResultDto(SOURCE_PATH_CHECK, false, String.join(" / ", badSources)));
            if (e6) { // E6·M6: 필요한 묶음은 한도의 70% 이하, 자료 전체는 한도의 1.5배 이상
                var mats = materials(draft);
                var needed = MaterialGateService.needed(bp, mats, limits);
                out.add(needed.ok() ? needed : needed.withStages("BLUEPRINT"));
                out.add(MaterialGateService.neededMin(bp, mats, limits));
                out.add(MaterialGateService.evidence(bp));
                out.add(MaterialGateService.confusing(bp));
                out.add(MaterialGateService.total(bp, mats, limits));
            }
            return out;
        }
    }

    /** 필요한 문서용 검사 결과를 관련 적은 문서의 것으로 바꾼다: 이름에 표시하고 다시 돌릴 단계를 관련 적은 자료로 */
    private static GenCheckResultDto forFiller(GenCheckResultDto c) {
        return new GenCheckResultDto(c.name() + " (관련 적은 문서)", c.ok(), c.detail(), c.level()).withStages("FILLER");
    }

    /** 응시자가 기획안을 쓰는 파일(GeneratedTaskRepository 가 저장할 때 제목·머리말만 있는 틀로 만든다) */
    static final String PLAN_FILE = "기획안.md";

    /** BIZ 작성 문서 호출의 입력 첫 줄(요청 글 호출과 가른다) */
    static final String DOC_CALL_MARK = "[문서 하나만 쓴다]";

}
