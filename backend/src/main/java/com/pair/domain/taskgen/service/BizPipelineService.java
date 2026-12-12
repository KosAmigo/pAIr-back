package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;
import com.pair.domain.task.dto.DeliverableDto;
import com.pair.domain.taskgen.dto.BizAnswerDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BizWritingDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.FillerDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenFixOutcomeDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.entity.GenStep;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.TaskGenProperties;
import java.util.Objects;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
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
    /** 산출물 형태 선택(최근 선택을 기억해 같은 배치에서 형태가 섞이게 한다) */
    private final DeliverableService deliverables = new DeliverableService();

    @Override
    public Run<BizDraftDto> start(TaskGenRequest form) {
        return new BizRun(form, new StageCallService(ai, props, false), props.materialGate(), props.trapPresolveOn(), deliverables);
    }

    /** 다시 돌릴 단계: 품질 게이트 → 결과에 담긴 단계 → 검사 이름 표. 모르면 빈 집합 */
    static Set<Stage> owners(GenCheckResultDto c) {
        Set<Stage> gate = StageRouteService.gateOwners(c, true);
        if (gate != null) return gate;
        Set<Stage> given = StageRouteService.given(c);
        if (given != null) return given;
        String n = TaskPipelineService.canonicalName(c.name());
        if (n.equals(TaskPipelineService.BLUEPRINT_SENTENCE_CHECK)) return EnumSet.of(Stage.BLUEPRINT);
        if (n.equals(TaskPipelineService.M6_TOTAL_CHECK)) return EnumSet.of(Stage.FILLER);
        if (n.equals(BizCheckService.SOLVE)) return EnumSet.of(Stage.WRITING);
        if (n.equals(BizSoloSolveService.NO_DATA_NAME)) return EnumSet.of(Stage.WRITING);
        // 계산식 숫자는 자료의 숫자표에서만 나오므로 글이 아니라 정답 쪽(계산식)이 틀린 것이다
        if (n.equals(BizCheckService.CALC) || n.equals(BizCheckService.CALC_NUMBERS) || n.equals(BizCheckService.WRONG_ANSWERS)
                || n.equals(BizCheckService.HIDDEN_FLAW) || n.equals(BizCheckService.TRAP_QUESTION)) return EnumSet.of(Stage.ANSWER);
        if (n.equals(TaskPipelineService.MENTION_CHECK) || n.equals(TaskPipelineService.FILLER_CHECK) || n.equals(TaskPipelineService.GEN_META_CHECK)) return EnumSet.of(Stage.WRITING);
        if (n.equals(TaskWritingService.CIRCULAR_CHECK) || n.equals(TaskWritingService.NEEDED_LIST_CHECK)) return EnumSet.of(Stage.WRITING);
        if (n.equals(BizDocDateGuardService.CHECK) || n.equals(BizMailRequestService.CHECK)) return EnumSet.of(Stage.WRITING);
        if (n.equals(DocKindService.CHECK) || n.equals(DocKindService.VOICE_CHECK) || BizCheckService.isShape(n)) return EnumSet.of(Stage.WRITING);
        if (n.equals(TaskPipelineService.FLAW_POINTER_CHECK)) return EnumSet.of(Stage.WRITING);
        if (n.equals(BizCheckService.FOLLOW_UP) || n.equals(TaskPipelineService.DUPLICATE_CHECK) || n.equals(TaskPipelineService.META_CHECK)) return EnumSet.of(Stage.WRITING);
        if (n.equals(BizCheckService.TRAP) || n.equals(BizCheckService.LEAK) || n.equals(BizCheckService.JUDGMENT) || n.equals(TaskPipelineService.FACTS_CHECK)
                || n.equals(TaskPipelineService.BASIS_CHECK) || n.equals(BizNumbersService.NAME)) return EnumSet.of(Stage.WRITING);
        if (n.equals(TaskPipelineService.CHOICE_CHECK)) return EnumSet.of(Stage.BLUEPRINT); // 보기는 설계도 사례와 코드가 만든다
        if (n.equals(BizQuestionService.CHECK)) return EnumSet.of(Stage.QUESTIONS);
        // 문항 근거는 코드가 설계도 사실의 문서에서 정하므로, 근거가 모자라거나 없는 경로면 설계도의 사실 자리 문제다
        if (n.equals(TaskPipelineService.SOURCE_PATH_CHECK) || n.equals(BizCheckService.SOURCES)) return EnumSet.of(Stage.BLUEPRINT);
        return EnumSet.noneOf(Stage.class);
    }

    /** 설계도 분량 계획(BizLengthService.plan)의 필요한 묶음이 맥락 한도의 NEEDED_MAX_RATIO 를 넘는가 */
    static boolean neededPlanOver(BlueprintDto bp, int minutes) {
        int max = (int) Math.floor(com.pair.domain.task.dto.AiLimitsDto.forMinutes(minutes).contextChars() * MaterialGateService.NEEDED_MAX_RATIO);
        return BizLengthService.plan(bp, minutes).neededTotal() > max;
    }

    /** 이 설계도의 관련 적은 자료 경로가 상세에 든 형식 실패는 관련 적은 자료를 만든 단계로: 필요한 문서 쪽(작성)과 달리 관련 적은 자료만 다시 만든다 */
    static Set<Stage> ownersFor(GenCheckResultDto c, BlueprintDto bp) {
        if (bp != null && !c.ok() && BizCheckService.FORMAT.equals(c.name()) && c.detail() != null
                && nz(bp.fillers()).stream().anyMatch(f -> f.path() != null && c.detail().contains(f.path()))) {
            return EnumSet.of(Stage.FILLER);
        }
        return owners(c);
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

    /** 관련 적은 자료를 쓰는 가상 스레드 작업. execute 가 예외로 끝나면 이 작업이 AI 호출을 계속하지 않게 멈춘다 */
    static final class FillerRun {
        volatile java.util.concurrent.CompletableFuture<FillerDto> job;
        final java.util.concurrent.atomic.AtomicReference<Thread> thread = new java.util.concurrent.atomic.AtomicReference<>();

        /** 아직 도는 작업을 취소하고 끊는다. 이어 만들 때 옛 작업이 같은 실행 상태를 쓰지 않게 끝나기를 최대 10초 기다린다 */
        void stop() {
            java.util.concurrent.CompletableFuture<FillerDto> j = job;
            if (j == null || j.isDone()) return;
            j.cancel(true);
            Thread t = thread.get();
            if (t == null) return;
            t.interrupt();
            try {
                t.join(java.time.Duration.ofSeconds(10));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static final class BizRun extends StagedRunService<BizDraftDto> {
        private BizWritingDto writing;
        private BizQuestionsDto questions;
        private BizAnswerDto answer;
        private FillerDto filler;
        private boolean fillerSent;
        /** 바로 앞 날짜 검사에서 걸린 (문서, 이유) 서명: 같은 문서가 같은 이유로 또 걸리면 경고로 내린다 */
        private final java.util.Set<String> dateSeen = new java.util.HashSet<>();
        /** 이미 사건 기록으로 다시 쓴 필요한 문서(문서 경로): 작업마다 문서당 1번만 다시 쓴다 */
        private final java.util.Set<String> refilled = new java.util.HashSet<>();
        private final DeliverableService deliverableChooser;
        /** 이 설계도에 정한 산출물 형태(설계도를 다시 만들면 다시 정한다) */
        private DeliverableDto deliverable;

        /** 설계도 직후 함정 사전 풀이(기록만)를 돌리는가 */
        private final boolean trapPresolve;

        BizRun(TaskGenRequest form, StageCallService calls, boolean e6, boolean trapPresolve, DeliverableService deliverableChooser) {
            super(form, calls, e6);
            this.trapPresolve = trapPresolve;
            this.deliverableChooser = deliverableChooser;
        }

        private DeliverableDto deliverable() {
            if (deliverable == null) deliverable = deliverableChooser.choose(bp);
            return deliverable;
        }

        @Override
        Set<Stage> allStages() {
            return e6 ? ALL_E6 : ALL;
        }

        @Override
        Function<GenCheckResultDto, Set<Stage>> owners() {
            return c -> ownersFor(c, bp);
        }

        @Override
        Stage answerFollows() {
            return Stage.WRITING;
        }

        @Override
        BizDraftDto execute(StageRouteService.Plan plan, Consumer<GenStepDto> onStep) {
            FillerRun run = new FillerRun();
            try {
                return executeStages(plan, onStep, run);
            } finally {
                run.stop();
            }
        }

        private BizDraftDto executeStages(StageRouteService.Plan plan, Consumer<GenStepDto> onStep, FillerRun run) {
            Set<Stage> st = stagesOf(plan);
            boolean restart = restarts(plan);
            if (st.contains(Stage.BLUEPRINT)) {
                onStep.accept(GenStepDto.of(GenStep.BLUEPRINT, STEP_BLUEPRINT));
                bp = blueprint(plan == null ? "" : StageRouteService.feedback(plan.all()));
                deliverable = null;
                refilled.clear();
                if (trapPresolve) blueprintFixes.add(BizTrapPresolveService.run(calls, bp));
            }
            // 관련 적은 자료는 설계도만 있으면 쓸 수 있다: 작성·문항·정답 쪽과 동시에 돌려 가장 느린 단계를 겹친다.
            // 파일 분량은 BizLengthService 가 설계도에서 계산한다(처음). 다시 쓸 때는 이미 쓴 필요한 문서의 실제 분량으로 다시 계산한다
            java.util.concurrent.CompletableFuture<FillerDto> fillerJob = null;
            if (e6 && st.contains(Stage.FILLER)) {
                onStep.accept(GenStepDto.of(GenStep.FILLER, STEP_FILLER));
                List<GenCheckResultDto> fillerFailed = restart || st.contains(Stage.BLUEPRINT) ? List.of() : nz(plan.byStage().get(Stage.FILLER));
                String fillerFeedback = restart ? "" : StageRouteService.feedback(plan.byStage().get(Stage.FILLER));
                BizWritingDto written = st.contains(Stage.BLUEPRINT) ? null : writing; // 동시에 도는 작성이 바꾸기 전의 글
                fillerJob = java.util.concurrent.CompletableFuture.supplyAsync(() -> fill(fillerFeedback, fillerFailed, written), r -> run.thread.set(Thread.ofVirtual().start(r)));
                run.job = fillerJob;
            }
            if (st.contains(Stage.WRITING)) {
                onStep.accept(GenStepDto.of(GenStep.WRITING, STEP_WRITING));
                List<GenCheckResultDto> wFailed = restart ? List.of() : nz(plan.byStage().get(Stage.WRITING));
                String wFeedback = restart ? "" : TaskWritingService.writerFeedback(plan.byStage().get(Stage.WRITING), visibleText());
                boolean shapeOnly = writing != null && !wFailed.isEmpty() && wFailed.stream().allMatch(c -> BizCheckService.isShape(c.name()));
                BizWritingDto brokenFixed = fixBroken(wFailed, wFeedback);
                writing = brokenFixed != null ? brokenFixed : shapeOnly ? fixShape(wFeedback) : write(wFeedback);
                List<String> filler = fillerNarration();
                if (!fillerSent && !filler.isEmpty()) {
                    fillerSent = true;
                    writing = rewriteDocs(TaskWritingService.fillerFeedback(filler), filler);
                }
                writing = polishStyle(writing);
                writing = withoutEmptyLines(writing);
                writing = polishIfChanged(refillNeeded(writing));
                writing = polishIfChanged(ensureMailRequest(writing));
                earlyWritingGate(onStep);
                writing = alignedDates(withRecords(writing));
            }
            if (st.contains(Stage.QUESTIONS)) {
                onStep.accept(GenStepDto.of(GenStep.QUESTIONS, STEP_QUESTIONS));
                String qFeedback = restart ? "" : TaskWritingService.writerFeedback(plan.byStage().get(Stage.QUESTIONS), questionsText());
                if (!qFeedback.isEmpty() && !questionsText().isEmpty()) qFeedback += "\n직전 문항 원문(같은 문구를 되풀이하지 말고 표현을 바꿔 다시 쓴다):\n" + questionsText();
                questions = questions(qFeedback);
                BizQuestionsDto basisFixed = BizQuestionFixService.fix(calls, Stage.QUESTIONS, bp, form.trap(), questions, visibleText());
                if (!basisFixed.equals(questions)) {
                    blueprintFixes.add("함정 문항 문장이 보고 기준을 가리키지 않아 그 문항 문장만 고쳐 씀");
                    questions = basisFixed;
                }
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
                filler = polishFiller(filler);
                topUpTotal();
            }
            return build();
        }

        /** 지금 단계 결과로 Draft 를 조립하고 검사를 새로 만든다 */
        private BizDraftDto build() {
            List<BizDraftDto.QuestionDraft> assembled = BizQuestionService.assemble(bp, questions, answer, writing);
            BizDraftDto draft = TaskAssemblyService.biz(form, bp, writing, assembled, answer, filler, deliverable());
            checks = preChecks(assembled, draft);
            return draft;
        }

        @Override
        boolean keepBasisWords() {
            return true;
        }

        /** 답 노출 문장만 고침: 설명, 요구사항, 문서 쪽 글, 후속 질문, 문항 문구에서 문장을 바꾼다 */
        @Override
        BizDraftDto replaceSentences(Map<String, String> fixes) {
            BizWritingDto w = writing;
            List<BizDraftDto.DocDraft> docs = w.documents().stream().map(d -> new BizDraftDto.DocDraft(d.path(), GateSentenceFixService.replacedAll(d.pages(), fixes))).toList();
            BizWritingDto nw = new BizWritingDto(GateSentenceFixService.replacedAll(w.description(), fixes), GateSentenceFixService.replacedAll(w.requirements(), fixes), docs,
                    GateSentenceFixService.replaced(w.taskFollowUp(), fixes));
            BizQuestionsDto nq = questions == null ? null : new BizQuestionsDto(questions.questions().stream()
                    .map(q -> new BizQuestionsDto.Question(q.id(), GateSentenceFixService.replaced(q.content(), fixes), q.choices())).toList());
            if (nw.equals(w) && java.util.Objects.equals(nq, questions)) return null;
            writing = nw;
            questions = nq;
            return build();
        }

        /**
         * 마무리 수정: 저장 직전 draft 의 설명, 요구사항, 문서(필요한 문서와 관련 적은 문서)를 과제 수정 에이전트가 사본에서 고친다.
         * 숫자, 날짜, 이름, 소제목이 바뀌었으면 거절한다. 고친 글을 이 실행의 글 단계(writing)와 관련 적은 자료(filler)에 되돌려 써서 검사를 새로 만든다
         */
        @Override
        public GenFixOutcomeDto<BizDraftDto> finalFix(BizDraftDto draft, List<GenCheckResultDto> failed, GenFixService fixer) {
            if (fixer == null || !fixer.finalFixOn() || writing == null) return null;
            var before = GenFixService.toTask(draft.code() == null ? "generated" : draft.code(),draft.description(), draft.requirements(), draft.documents());
            GenFixService.Attempt a = fixer.attempt(before, failed);
            if (a == null) return null;
            if (a.fixed() == null) return new GenFixOutcomeDto<>(null, a.costUsd(), a.record());
            List<String> damage = GenFixService.damage(before, a.fixed());
            if (!damage.isEmpty()) {
                a.record().put("outcome", "reverted");
                a.record().put("damage", damage);
                return new GenFixOutcomeDto<>(null, a.costUsd(), a.record());
            }
            BizWritingDto nw = GenFixService.applyWriting(writing, a.fixed());
            FillerDto nf = filler == null ? null : GenFixService.applyFiller(filler, a.fixed());
            if (nw.equals(writing) && java.util.Objects.equals(nf, filler)) {
                a.record().put("outcome", "reverted");
                a.record().put("note", "고쳤다고 했지만 바뀐 글이 없음");
                return new GenFixOutcomeDto<>(null, a.costUsd(), a.record());
            }
            a.record().put("changedChars", GenFixService.changedChars(before, a.fixed()));
            writing = nw;
            filler = nf;
            return new GenFixOutcomeDto<>(build(), a.costUsd(), a.record());
        }

        /**
         * E6·M6 단계 4': 결함을 모르는 싼 모델이 관련 적은 문서·CSV 를 쓴다. 파일마다 BizLengthService 가 정한 분량을 준다.
         * 다시 쓸 때: 문장 시작 반복만 걸리면 걸린 문장만 고치고, 자료 전체가 품질 게이트보다 10% 이내로 모자라면 문서 하나만 늘리고,
         * 그 밖에는 걸린 문서만(못 찾으면 전부) 이미 쓴 필요한 문서의 실제 분량으로 다시 계산한 목표로 다시 쓴다
         */
        private FillerDto fill(String feedback, List<GenCheckResultDto> failed, BizWritingDto written) {
            if (bp.fillers().isEmpty()) return new FillerDto(List.of());
            Map<String, Integer> chars = written == null ? BizLengthService.plan(bp, form.minutes()).fillers() : actualTargets(written);
            if (filler != null && !failed.isEmpty()) {
                if (failed.stream().allMatch(c -> c.name().endsWith(FILLER_SUFFIX) && BizCheckService.isShape(c.name().substring(0, c.name().length() - FILLER_SUFFIX.length())))) {
                    FillerDto fixed = fixFillerShape(feedback, chars);
                    if (fixed != null) return fixed;
                }
                boolean hasTotal = failed.stream().anyMatch(c -> c.name().equals(TaskPipelineService.M6_TOTAL_CHECK));
                if (written != null && failed.stream().allMatch(c -> c.name().equals(TaskPipelineService.M6_TOTAL_CHECK))) {
                    FillerDto longer = lengthenOne(written);
                    if (longer != null) return longer;
                } else if (hasTotal) {
                    // 14차 regional-donor-review: 1.5%(444자) 모자라 덧붙이기로 풀릴 일이 필러 통째 재생성(2697초)이 됐는데 이유가 기록에 없었다
                    blueprintFixes.add("자료 전체 부족을 덧붙이지 않고 필러를 다시 씀: " + (written == null ? "이미 쓴 필요한 문서 글이 없음" : "다른 실패와 함께 걸림 " + failed.stream().map(GenCheckResultDto::name).toList()));
                }
            }
            // 다시 쓸 때는 걸린 문서만 쓰고 나머지는 이전 것을 그대로 둔다(걸린 문서를 못 찾으면 전부)
            Set<String> only = filler == null || failed.isEmpty() ? Set.of() : new java.util.LinkedHashSet<>(FillerService.flaggedPaths(filler, failed));
            if (filler != null && !failed.isEmpty()) only.addAll(FillerService.missingPaths(filler, bp)); // 빈 응답으로 빠진 파일은 걸린 문서와 상관없이 다시 만든다
            return writeFillers(chars, feedback, only);
        }

        private FillerDto writeFillers(Map<String, Integer> chars, String feedback, Set<String> only) {
            Map<String, Integer> asked = new java.util.LinkedHashMap<>(chars);
            List<String> inputs = new ArrayList<>();
            if (only.isEmpty() || filler == null) {
                inputs.addAll(FillerService.inputs(bp, asked, feedback, only.isEmpty() ? null : only));
            } else {
                // 이미 덧붙여 길어진 문서를 다시 쓸 때는 짧은 기본 길이로 돌아가 합계가 줄지 않게 이 길이를 유지하라고 요청한다(farm 시도 4: 4002자 문서가 2300자대로)
                for (String p : only) {
                    var now = filler.files().stream().filter(x -> x.path().equals(p)).findFirst().orElse(null);
                    int len = FillerService.lengthOf(now);
                    String keep = FillerService.keepLengthNote(len, asked.getOrDefault(p, 0));
                    if (!keep.isEmpty()) asked.put(p, len);
                    inputs.addAll(FillerService.inputs(bp, asked, feedback + keep, Set.of(p)));
                }
            }
            FillerDto fresh = freshFiller(inputs, asked);
            Set<String> expected = new java.util.LinkedHashSet<>(only.isEmpty() ? bp.fillers().stream().map(BlueprintDto.Filler::path).toList() : only);
            Set<String> empty = new java.util.LinkedHashSet<>(FillerService.missingPaths(fresh, bp));
            empty.retainAll(expected);
            if (!empty.isEmpty()) { // 빈 응답으로 빠진 파일은 다음 시도까지 가지 않고 그 파일만 한 번 더 부른다
                blueprintFixes.add("필러 빈 응답으로 만들어지지 않은 파일만 한 번 더 부름: " + empty);
                fresh = FillerService.replaced(fresh, freshFiller(FillerService.inputs(bp, asked, feedback, empty), asked), bp);
            }
            recordYield(fresh, asked);
            return only.isEmpty() || filler == null ? fresh : FillerService.replaced(filler, fresh, bp);
        }

        /** report 에 필러 파일마다 요청 글자 수와 실제 글자 수를 남긴다(다음 차수에서 수율 55% 를 확인한다) */
        private void recordYield(FillerDto fresh, Map<String, Integer> asked) {
            List<String> parts = new ArrayList<>();
            for (var x : fresh.files()) {
                if (!x.path().endsWith(".pdf") || !asked.containsKey(x.path())) continue;
                int want = FillerService.capByKind(bp, asked).getOrDefault(x.path(), asked.get(x.path()));
                parts.add(BizCheckService.titleOf(x.path()) + " 요청 " + FillerService.requestChars(bp, x.path(), want) + "자, 실제 " + FillerService.lengthOf(x) + "자");
            }
            if (!parts.isEmpty()) blueprintFixes.add("필러 요청 대 실제 글자 수(수율 확인): " + String.join(" / ", parts));
        }

        /** 입력들로 필러를 동시에 불러 받은 문서를 돌려준다. 표 줄이 많거나 CSV 가 크면 다시 쓰지 않고 코드로 줄인다 */
        private FillerDto freshFiller(List<String> inputs, Map<String, Integer> chars) {
            FillerDto raw = FillerService.merge(calls.callParallel(Stage.FILLER, TaskPromptService.filler(true), inputs, FillerDto.class));
            return FillerService.csvTrimmed(FillerService.tablesTrimmed(FillerService.sanitized(raw, bp)), FillerService.capByKind(bp, chars));
        }

        /** 이미 쓴 필요한 문서·CSV 의 실제 첨부 글자로 다시 계산한 관련 적은 자료 목표 */
        private Map<String, Integer> actualTargets(BizWritingDto written) {
            int fixed = 0, neededBody = 0, neededDocs = 0;
            for (var d : written.documents()) {
                int n = attachedText(d.pages()).length();
                fixed += n;
                if (bp.neededFiles().contains(d.path())) {
                    neededBody += Math.max(0, n - BizLengthService.HEAD_CHARS);
                    neededDocs++;
                }
            }
            for (var f : BizNumbersService.csvFiles(bp)) fixed += f.content().length();
            int avg = neededDocs == 0 ? 2000 : neededBody / neededDocs;
            return BizLengthService.fillerTargets(bp, limits.contextChars(), fixed, avg);
        }

        /** 문장 시작 반복으로 걸린 관련 적은 문서: 걸린 문장만 고치고, 그래도 걸리는 문서만 다시 쓴다. 걸린 문서를 못 찾으면 null */
        private FillerDto fixFillerShape(String feedback, Map<String, Integer> chars) {
            Set<String> redo = new java.util.LinkedHashSet<>();
            List<DevDraftDto.FileDraft> files = new ArrayList<>();
            boolean any = false;
            for (var f : filler.files()) {
                String kind = FillerService.kindOf(bp, f.path());
                if (!f.path().endsWith(".pdf") || fillerShapeOk(f, kind)) {
                    files.add(f);
                    continue;
                }
                any = true;
                List<String> fixed = BizSentenceFixService.fix(calls, Stage.FILLER, kindGuide(kind), List.of(f.content()), List.of());
                var candidate = fixed == null ? null : new DevDraftDto.FileDraft(f.path(), fixed.getFirst());
                if (candidate != null && fillerShapeOk(candidate, kind)) files.add(candidate);
                else {
                    files.add(f);
                    redo.add(f.path());
                }
            }
            if (!any) return null;
            filler = new FillerDto(files);
            return redo.isEmpty() ? filler : writeFillers(chars, feedback, redo);
        }

        private boolean fillerShapeOk(DevDraftDto.FileDraft f, String kind) {
            var docs = FillerService.bizDocs(new FillerDto(List.of(f)), bp);
            return docs.isEmpty() || shapeOk(docs.getFirst(), kind);
        }

        /**
         * 자료 전체가 품질 게이트(한도 1.5배)보다 한도의 45% 이내로 모자랄 때: 종류 상한까지 여유가 큰 관련 적은 문서부터 나눠 지금 글에 기록을 덧붙여 늘린다.
         * 모자람이 더 크거나 여유가 부족분에도 못 미치면 null
         */
        private FillerDto lengthenOne(BizWritingDto written) {
            // 모델이 늘린 글이 목표보다 짧게 나와 또 조금 모자라는 일이 있어(2026-12-04 store 4회차 0.9% 부족) 닿을 때까지 최대 3번 늘린다
            FillerDto result = null;
            int notes = blueprintFixes.size();
            for (int round = 0; round < LENGTHEN_ROUNDS; round++) {
                FillerDto next = lengthenOnce(written);
                if (next == null) break;
                // 다듬은 뒤 글자 수로 다시 재고, 파일마다 이전보다 긴 글만 받는다(farm 시도 1: 덧붙인 뒤 합계가 2091자 줄었다)
                FillerDto kept = FillerService.longerOnly(filler, polishFiller(next), bp);
                if (FillerService.totalLength(kept) <= FillerService.totalLength(filler)) {
                    blueprintFixes.add("덧붙인 글이 이전보다 길지 않아 덧붙이기를 멈춤");
                    break;
                }
                filler = kept;
                result = kept;
            }
            // 14차: 아무 이유도 기록하지 못하고 null 이 되는 길(지금 글로 계산한 합계가 이미 품질 게이트 이상)이 있어 필러 통째 재생성의 원인을 알 수 없었다
            if (result == null && blueprintFixes.size() == notes) blueprintFixes.add("자료 전체 부족을 덧붙이려 했으나 지금 글로 계산한 합계가 이미 품질 게이트 이상이라 덧붙일 것이 없어 필러를 다시 씀");
            return result;
        }

        /** 지금 글(필요한 문서, CSV, 관련 적은 자료)로 센 자료 전체가 품질 게이트(한도 1.5배)에 모자란 글자 수. 0 이하면 닿았다 */
        private int totalDeficit(BizWritingDto written) {
            int total = 0;
            for (var d : written.documents()) total += attachedText(d.pages()).length();
            for (var f : BizNumbersService.csvFiles(bp)) total += f.content().length();
            for (var d : FillerService.bizDocs(filler, bp)) total += attachedText(d.pages()).length();
            for (var f : FillerService.bizCsvs(filler)) total += f.content().length();
            return (int) Math.ceil(limits.contextChars() * MaterialGateService.TOTAL_MIN_RATIO) - total;
        }

        /**
         * 관련 적은 자료가 막 나온 같은 시도 안에서 자료 전체가 품질 게이트에 조금 모자라면 바로 늘린다. 12-03 이후 이 검사로 시도가 12번 떨어졌는데 모두 1~11% 모자란 것이라
         * (시도 하나 2300~5500초), 다음 시도까지 가지 않고 이미 있는 덧붙이기(lengthenOne)를 먼저 돈다. 한도의 45%를 넘게 모자라거나 종류 상한까지 여유가 없으면 건드리지 않아 다음 시도가 필러를 다시 쓴다
         */
        private void topUpTotal() {
            if (writing == null || filler == null || nz(bp.fillers()).isEmpty()) return;
            int deficit = totalDeficit(writing);
            if (deficit <= 0) return;
            blueprintFixes.add("자료 전체가 품질 게이트보다 " + deficit + "자 모자라 같은 시도 안에서 관련 적은 자료를 덧붙임");
            lengthenOne(writing); // 덧붙이기가 다듬은 글을 filler 에 직접 넣는다(다듬은 뒤 글자 수로 다시 잰다)
        }

        private FillerDto lengthenOnce(BizWritingDto written) {
            int deficit = totalDeficit(written);
            int min = (int) Math.ceil(limits.contextChars() * MaterialGateService.TOTAL_MIN_RATIO);
            if (deficit <= 0) return null;
            if (deficit > min * BizLengthService.SHORT_FIX_RATIO) {
                blueprintFixes.add("자료 전체 부족 " + deficit + "자가 한도의 " + Math.round(BizLengthService.SHORT_FIX_RATIO * 100) + "%를 넘어 덧붙이지 않고 필러를 다시 씀");
                return null;
            }
            int want = deficit + Math.max(500, deficit / 2); // 모델이 목표보다 짧게 써도 넘게
            // 여유가 큰 문서부터 나눠 한 번의 동시 호출로 늘린다(한 문서씩 차례로 부르면 호출마다 대기가 겹쳐 시간이 길어졌다: 9차 362 덧붙이기 5번)
            List<DevDraftDto.FileDraft> byRoom = filler.files().stream().filter(f -> f.path().endsWith(".pdf"))
                    .sorted(java.util.Comparator.comparingInt((DevDraftDto.FileDraft f) -> -roomOf(f))).toList();
            Map<String, Integer> chars = new java.util.LinkedHashMap<>();
            List<String> inputs = new ArrayList<>();
            int left = want;
            for (var f : byRoom) {
                int add = Math.min(left, roomOf(f));
                if (left <= 0 || add < 300) break;
                int now = PdfMarkdownService.plain(f.content()).length();
                String extend = "[지금 글: 그대로 두고 늘린다]\n" + f.content() + "\n\n위 글의 머리 정보·소제목·문장을 그대로 두고, 같은 종류의 실제 기록(날짜·항목·담당이 있는 줄, 표 행, 짧은 문단)을 더해 본문이 약 "
                        + (now + add) + "자가 되게 글 전체를 다시 낸다(지금 약 " + now + "자, 약 " + add + "자 더). 다른 파일 내용은 지어내지 않는다.";
                chars.put(f.path(), now + add);
                inputs.addAll(FillerService.inputsExact(bp, chars, extend, Set.of(f.path())));
                left -= add;
            }
            // 여유가 부족분 자체(여유분 제외)는 덮으면 나눠 덧붙인다. 그것도 못 덮으면 덧붙여도 닿지 않으니 필러를 다시 쓴다
            if (left > 0 && want - left < deficit) {
                blueprintFixes.add("자료 전체 부족 " + deficit + "자를 덧붙이려 했으나 종류 상한까지 남은 여유가 " + (want - left) + "자뿐이라(필요 " + want + "자) 필러를 다시 씀");
                return null;
            }
            return FillerService.replaced(filler, freshFiller(inputs, chars), bp);
        }

        /** 종류 상한(0.95)까지 이 필러 문서에 더 쓸 수 있는 본문 글자 수 */
        private int roomOf(DevDraftDto.FileDraft f) {
            DocKindService.Limit l = DocKindService.limitOf(FillerService.kindOf(bp, f.path()));
            return (int) ((l == null ? 6000 : l.chars()) * 0.95) - PdfMarkdownService.plain(f.content()).length();
        }


        /** 응시자가 첨부할 수 있는 파일(경로 → 글): 문서(응시 화면 첨부와 같은 글), CSV */
        private static java.util.Map<String, String> materials(BizDraftDto d) {
            java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
            for (var doc : d.documents()) m.put(doc.path(), attachedText(doc.pages()));
            for (var f : d.csvFiles()) m.put(f.path(), f.content() == null ? "" : f.content());
            return m;
        }

        @Override
        List<GenCheckResultDto> blueprintOnlyChecks(BlueprintDto b) {
            GenCheckResultDto frame = BizExposureService.frameCheck(b);
            return e6 ? List.of(MaterialGateService.evidence(b), MaterialGateService.confusing(b), frame) : List.of(frame);
        }

        /** 설계도 코드 검사 + (E6·M6 켜짐) 필요한 묶음·관련 적은 자료 목록 검사 */
        @Override
        List<String> blueprintProblems(BlueprintDto b) {
            List<String> problems = new ArrayList<>(BlueprintService.problems(b, true));
            if (e6) {
                problems.addAll(BlueprintService.materialProblems(b, true, form.minutes()));
                if (problems.isEmpty()) problems.addAll(BizLengthService.plan(b, form.minutes()).problems()); // 목록이 맞을 때만 분량을 계산한다
            }
            problems.addAll(BizBlueprintService.csvBudgetProblems(b, form.minutes()));
            problems.addAll(BizQuestionService.sourceProblems(b));
            problems.addAll(BizBlueprintService.qualityProblems(b, form.minutes(), form.trap()));
            return problems;
        }

        @Override
        BlueprintDto codeFixed(BlueprintDto b) {
            return BizBlueprintService.codeFixed(b, form.minutes());
        }

        private BlueprintDto blueprint(String feedback) {
            String system = TaskPromptService.blueprint(true, form.minutes(), TaskPromptService.stageDepth(true, form.minutes(), e6), e6);
            String user = "제한 시간: " + form.minutes() + "분\n주제: " + form.topic() + "\n함정: " + form.trap() + (feedback.isEmpty() ? "" : "\n\n" + feedback);
            return blueprintWithRetries(system, user, com.pair.domain.taskgen.dto.BizBlueprintDto.class, o -> BizBlueprintFixService.fix(o, form.minutes(), blueprintFixes), com.pair.domain.taskgen.dto.BizBlueprintDto::toBlueprint, true);
        }

        /**
         * BIZ 작성: 문서마다 따로 동시에 부르고(그 문서 자리의 사실만 준다), 그다음 요청 글(설명·요구사항·후속 질문)을 부른다.
         * 자기 자리 사실이 원문 그대로 빠진 문서는 바로 그 문서만 한 번 다시 쓴다(2026-12-02 paid-course: 짧은 메일이 판단 근거 사실 2개를 빼고 고쳐 씀).
         * 문서 사이 숫자·문장 겹침은 결정적 검사(자료 숫자가 숫자표와 같음, 같은 문장 한 번)가 본다
         */
        private BizWritingDto write(String feedback) {
            List<Integer> all = new ArrayList<>();
            for (int i = 0; i < bp.docs().size(); i++) all.add(i);
            java.util.Map<String, BizDraftDto.DocDraft> byPath = new java.util.LinkedHashMap<>();
            callDocs(all, i -> feedback, byPath);
            List<Integer> missing = new ArrayList<>();
            java.util.Map<Integer, List<String>> lost = new java.util.LinkedHashMap<>();
            for (int i : all) {
                var d = byPath.get(bp.docs().get(i).path());
                List<String> gone = d == null ? List.of() : missingFacts(bp.docs().get(i).path(), d.pages());
                if (!gone.isEmpty()) { missing.add(i); lost.put(i, gone); }
            }
            if (!missing.isEmpty()) callDocs(missing, i -> join(feedback, missingFeedback(lost.get(i))), byPath);
            BizWritingDto brief = calls.call(Stage.WRITING, TaskPromptService.WRITING_BIZ_BRIEF, TaskWritingService.bizBriefInput(bp, form.minutes(), feedback) + DeliverableService.promptBlock(deliverable()), BizWritingDto.class);
            return new BizWritingDto(nz(brief.description()), TaskWritingService.plainRequirements(brief.requirements()), new ArrayList<>(byPath.values()), brief.taskFollowUp() == null ? "" : brief.taskFollowUp());
        }

        /** idx 문서들을 문서별 호출로 쓰고 byPath 에 넣는다(머리 정보는 코드가 채운다). 문서 순서는 설계도 순서 */
        private void callDocs(List<Integer> idx, java.util.function.IntFunction<String> feedbackFor, java.util.Map<String, BizDraftDto.DocDraft> byPath) {
            if (idx.isEmpty()) return;
            List<String> inputs = idx.stream().map(i -> TaskWritingService.bizDocInput(bp, bp.docs().get(i), form.minutes(),
                    join(feedbackFor.apply(i), BizMailRequestService.noteFor(deliverable(), bp, bp.docs().get(i).path())), DOC_CALL_MARK)).toList();
            List<BizWritingDto> parts = calls.callParallel(Stage.WRITING, TaskPromptService.WRITING_BIZ_DOC, inputs, BizWritingDto.class);
            java.util.Map<String, BizDraftDto.DocDraft> fresh = new java.util.LinkedHashMap<>();
            for (int k = 0; k < idx.size(); k++) {
                String path = bp.docs().get(idx.get(k)).path();
                List<BizDraftDto.DocDraft> got = parts.get(k) == null ? List.of() : nz(parts.get(k).documents());
                got.stream().filter(d -> d != null && path.equals(d.path())).findFirst().or(() -> got.stream().filter(Objects::nonNull).findFirst())
                        .ifPresent(d -> fresh.put(path, new BizDraftDto.DocDraft(path, DocKindService.withHead(DocKindService.assign(bp.docs()).get(path), path, nz(d.pages()), DocKindService.cast(bp)))));
            }
            java.util.Map<String, BizDraftDto.DocDraft> merged = new java.util.LinkedHashMap<>();
            for (var d : bp.docs()) {
                var x = fresh.containsKey(d.path()) ? fresh.get(d.path()) : byPath.get(d.path());
                if (x != null) merged.put(d.path(), x);
            }
            byPath.clear();
            byPath.putAll(merged);
        }

        /** 이 문서 자리(place)의 사실 중 글에 원문 그대로 없는 것 */
        private List<String> missingFacts(String place, List<String> pages) {
            String text = String.join("\n", pages.stream().map(PdfMarkdownService::plain).toList());
            return factsAt(place).stream().filter(f -> !GenTextService.containsLike(text, f)).toList();
        }

        private List<String> factsAt(String place) {
            return bp.facts().stream().filter(f -> place.equals(f.place())).map(BlueprintDto.Fact::text).toList();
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
            return rewriteAt(idx, feedback, writing.documents());
        }

        /** idx 문서만 다시 쓰고 나머지(docs)와 요청 글은 그대로 둔다 */
        private BizWritingDto rewriteAt(List<Integer> idx, String feedback, List<BizDraftDto.DocDraft> docs) {
            java.util.Map<String, BizDraftDto.DocDraft> byPath = new java.util.LinkedHashMap<>();
            docs.forEach(d -> byPath.put(d.path(), d));
            callDocs(idx, i -> feedback, byPath);
            return new BizWritingDto(writing.description(), writing.requirements(), new ArrayList<>(byPath.values()), writing.taskFollowUp());
        }

        /**
         * 작성 재시도가 문서 모양 검사(SHAPE)뿐일 때: 문장 시작 반복은 걸린 문장만 고쳐 쓰고(BizSentenceFixService),
         * 그래도 걸리거나 다른 모양 문제(긴 문단·분량 상한 등)인 문서만 다시 쓴다. 걸리지 않은 문서와 요청 글은 그대로 둔다
         */
        private BizWritingDto fixShape(String feedback) {
            Map<String, String> kinds = DocKindService.assign(bp.docs());
            List<BizDraftDto.DocDraft> docs = new ArrayList<>();
            List<Integer> redo = new ArrayList<>();
            for (var d : writing.documents()) {
                String kind = kinds.get(d.path());
                if (shapeOk(d, kind)) { docs.add(d); continue; }
                List<String> fixed = BizSentenceFixService.fix(calls, Stage.WRITING, kindGuide(kind), d.pages(), factsAt(d.path()));
                var candidate = fixed == null ? null : new BizDraftDto.DocDraft(d.path(), fixed);
                if (candidate != null && shapeOk(candidate, kind)) docs.add(candidate);
                else {
                    docs.add(d);
                    for (int i = 0; i < bp.docs().size(); i++) if (bp.docs().get(i).path().equals(d.path())) redo.add(i);
                }
            }
            if (redo.isEmpty()) return new BizWritingDto(writing.description(), writing.requirements(), docs, writing.taskFollowUp());
            return rewriteAt(redo, feedback, docs);
        }

        /**
         * 빈 목록 줄('-' 만 있는 줄)은 코드가 지운다. 사건 없는 나열 문장은 문서를 다시 쓰게 하지 않고 걸린 문장만 고친다(polishStyle)
         * (예전에는 필요한 문서를 최대 세 번 통째로 다시 써서 비용의 대부분이 됐고, 그래도 8개 중 7개에 경고가 남았다)
         */
        private BizWritingDto withoutEmptyLines(BizWritingDto w) {
            List<BizDraftDto.DocDraft> docs = w.documents().stream().map(d -> new BizDraftDto.DocDraft(d.path(), TaskWritingService.withoutEmptyListLines(d.pages()))).toList();
            return new BizWritingDto(w.description(), w.requirements(), docs, w.taskFollowUp());
        }

        /** 필요한 문서와 배경 문서 끝에 코드가 만든 중립 숫자 기록 표를 붙인다(이미 있으면 그대로). 관련 적은 문서는 polishFiller 가 붙인다 */
        private BizWritingDto withRecords(BizWritingDto w) {
            List<BizDraftDto.DocDraft> docs = w.documents().stream().map(d -> new BizDraftDto.DocDraft(d.path(), BizRecordTableService.appended(d.path(), d.pages()))).toList();
            return new BizWritingDto(w.description(), w.requirements(), docs, w.taskFollowUp());
        }

        /**
         * 필요한 문서의 나열 문장 비율이 25%를 넘으면 경고로 남긴다(검수자가 본다). 예전에는 실패로 두어 작성 전체를 다시 하게 했지만,
         * 문장 단위 고치기(polishStyle)를 거친 뒤의 문체 문제는 실패가 아니다(기준 문서 4장)
         */
        private GenCheckResultDto neededListCheck() {
            List<String> bad = new ArrayList<>(), samples = new ArrayList<>();
            for (var d : writing.documents()) {
                if (!bp.neededFiles().contains(d.path())) continue;
                String text = BizRecordTableService.strippedPages(d.pages()).stream().map(PdfMarkdownService::plainKeepTables).collect(java.util.stream.Collectors.joining("\n"));
                List<String> facts = factsAt(d.path());
                List<String> hits = TaskWritingService.neededListHits(text, s -> BizSentenceFixService.isFact(s, facts));
                if (hits.isEmpty()) continue;
                bad.add(d.path());
                samples.addAll(hits.subList(0, Math.min(3, hits.size())));
            }
            if (bad.isEmpty()) return new GenCheckResultDto(TaskWritingService.NEEDED_LIST_CHECK, true, "필요한 문서가 사건 줄로 쓰여 있습니다.");
            return new GenCheckResultDto(TaskWritingService.NEEDED_LIST_CHECK, false, bad + " 문장의 " + TaskWritingService.NEEDED_LIST_FAIL_PERCENT
                    + "% 넘게가 값 없이 계획, 확인 업무만 나열합니다: " + String.join(" / ", samples.subList(0, Math.min(5, samples.size()))));
        }

        /**
         * Q2 문체(문장 시작 반복, 사건 없이 항목만 나열하는 문장): 걸린 문장만 고쳐 쓴다. 문서 전체는 다시 쓰지 않고 사실 문장·숫자는 그대로 둔다.
         * 고친 뒤에도 남으면 검사가 경고로 남긴다(실패 아님)
         */
        private BizWritingDto polishStyle(BizWritingDto w) {
            Map<String, String> kinds = DocKindService.assign(bp.docs());
            List<BizDraftDto.DocDraft> docs = new ArrayList<>();
            for (var d : w.documents()) docs.add(new BizDraftDto.DocDraft(d.path(), polishPages(Stage.WRITING, kinds.get(d.path()), d.pages(), factsAt(d.path()), bp.neededFiles().contains(d.path()))));
            return new BizWritingDto(w.description(), w.requirements(), docs, w.taskFollowUp());
        }

        /** 다시 쓴 문서가 있으면(글이 바뀌었으면) 새로 쓴 글에도 문장 고치기를 한 번 돌린다 */
        private BizWritingDto polishIfChanged(BizWritingDto w) {
            return w.equals(writing) ? writing : polishStyle(w);
        }

        /** 사람이 고칠 수 없는 날짜 문제(작성일 뒤의 일, 앞선 기한)를 필요한 문서에서 코드가 마지막으로 고친다. 기록 표를 붙인 뒤에 돈다 */
        private BizWritingDto alignedDates(BizWritingDto w) {
            return new BizWritingDto(w.description(), w.requirements(), BizDocDateGuardService.aligned(bp, w.documents()), w.taskFollowUp());
        }

        /**
         * 필요한 문서의 나열 문장이 고쳐 쓴 뒤에도 기준(25%)을 넘으면 그 문서만 사건 기록으로 한 번 다시 쓴다(18차: 6개 과제 모두 재발).
         * 새로 쓴 문서는 자기 자리 사실이 빠지지 않고 나열 문장이 줄었을 때만 받는다
         */
        private BizWritingDto refillNeeded(BizWritingDto w) {
            List<Integer> idx = new ArrayList<>();
            StringBuilder samples = new StringBuilder();
            for (int i = 0; i < bp.docs().size(); i++) {
                String path = bp.docs().get(i).path();
                var d = w.documents().stream().filter(x -> path.equals(x.path())).findFirst().orElse(null);
                if (d == null || !bp.neededFiles().contains(path) || refilled.contains(path)) continue;
                Map<String, Set<String>> hits = BizSentenceFixService.neededTargets(d.pages(), factsAt(path));
                if (hits.isEmpty()) continue;
                idx.add(i);
                samples.append("- ").append(BizCheckService.titleOf(path)).append(": ").append(String.join(" / ", hits.keySet().stream().limit(4).toList())).append('\n');
            }
            if (idx.isEmpty()) return w;
            String feedback = "직전 글의 아래 문장은 날짜, 사람, 한 일이 없는 확인·대조 나열이다. 같은 분량을 사건 기록(날짜, 담당자, 항목, 한 일이 있는 줄이나 표 행)으로 채워 다시 쓴다. "
                    + "새 숫자(금액, 건수)는 만들지 않는다. 사실 문장은 원문 그대로 둔다.\n" + samples;
            idx.forEach(i -> refilled.add(bp.docs().get(i).path()));
            BizWritingDto redone = rewriteAt(idx, feedback, w.documents());
            List<BizDraftDto.DocDraft> docs = new ArrayList<>();
            for (var d : w.documents()) {
                var n = redone.documents().stream().filter(x -> d.path().equals(x.path())).findFirst().orElse(d);
                boolean better = n != d && missingFacts(d.path(), n.pages()).isEmpty()
                        && BizSentenceFixService.neededTargets(n.pages(), factsAt(d.path())).size() < BizSentenceFixService.neededTargets(d.pages(), factsAt(d.path())).size();
                docs.add(better ? n : d);
            }
            blueprintFixes.add("필요한 문서 나열 문장이 남아 그 문서만 사건 기록으로 다시 씀: " + idx.size() + "개");
            return new BizWritingDto(w.description(), w.requirements(), docs, w.taskFollowUp());
        }

        /** 회신 메일 과제에서 받은 메일이 요청을 하지 않으면 그 메일만 한 번 다시 쓴다(18차 local-vaccination: 받은 메일에 요청이 한 줄도 없었다) */
        private BizWritingDto ensureMailRequest(BizWritingDto w) {
            List<Integer> idx = BizMailRequestService.missing(deliverable(), bp, w.documents());
            if (idx.isEmpty()) return w;
            BizWritingDto redone = rewriteAt(idx, BizMailRequestService.NOTE, w.documents());
            List<BizDraftDto.DocDraft> docs = new ArrayList<>();
            for (var d : w.documents()) {
                var n = redone.documents().stream().filter(x -> d.path().equals(x.path())).findFirst().orElse(d);
                docs.add(n != d && missingFacts(d.path(), n.pages()).isEmpty() && BizMailRequestService.hasRequest(n.pages()) ? n : d);
            }
            return new BizWritingDto(w.description(), w.requirements(), docs, w.taskFollowUp());
        }

        private FillerDto polishFiller(FillerDto f) {
            if (f == null) return null;
            List<DevDraftDto.FileDraft> files = new ArrayList<>();
            for (var x : f.files()) {
                if (!x.path().endsWith(".pdf")) {
                    files.add(x);
                    continue;
                }
                String polished = polishPages(Stage.FILLER, FillerService.kindOf(bp, x.path()), List.of(x.content()), List.of(), false).getFirst();
                files.add(new DevDraftDto.FileDraft(x.path(), BizRecordTableService.appended(x.path(), List.of(polished)).getFirst()));
            }
            return new FillerDto(files);
        }

        private List<String> polishPages(Stage stage, String kind, List<String> pages, List<String> facts, boolean needed) {
            List<String> out = pages;
            List<String> opened = BizSentenceFixService.fix(calls, stage, kindGuide(kind), out, facts);
            if (opened != null) out = opened;
            List<String> filled = BizSentenceFixService.fixEmpty(calls, stage, kindGuide(kind), out, facts);
            if (filled != null) out = filled;
            if (needed) {
                // 필요한 문서의 "확인함" 나열은 지우지 않고 날짜, 사람, 항목, 한 일이 있는 사건 줄로 바꾼다
                String docDate = BizDocDateGuardService.headDate(out);
                List<String> recorded = BizSentenceFixService.fixNeeded(calls, stage, kindGuide(kind), out, facts, docDate, !"회의록".equals(kind), peopleLine());
                if (recorded != null) out = recorded;
            }
            // 이름 조각("서 대리,")은 코드가 되살리거나 지운다. 항목 수, 긴 문단도 코드가 먼저 고친다. 문장이 바뀌어 사건 날짜가 달라졌을 수 있어 작성일을 본문에 다시 맞춘다
            out = BizNameFragmentService.fixed(out, DocKindService.cast(bp));
            return DocKindService.redate(kind, DocShapeFixService.fixed(kind, out, facts));
        }

        /** 사건 줄을 쓸 때 쓸 수 있는 사람(임원 뺀 회사 인물 목록) */
        private String peopleLine() {
            return CompanyRosterService.roster(DocKindService.cast(bp)).stream().filter(p -> !"EXEC".equals(p.role())).map(p -> p.label() + "(" + p.dept() + ")")
                    .collect(java.util.stream.Collectors.joining(", "));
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
            sb.append(DeliverableService.promptBlock(deliverable()));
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

        /** 글 깨짐 검사에 줄 작성 글: 설명과 요구사항, 후속 질문, 문서마다 하나 */
        private java.util.Map<String, String> writtenParts() {
            java.util.Map<String, String> parts = new java.util.LinkedHashMap<>();
            parts.put("[작성] 설명:", String.join("\n", nz(writing.description())) + "\n" + String.join("\n", nz(writing.requirements())) + "\n" + (writing.taskFollowUp() == null ? "" : writing.taskFollowUp()));
            writing.documents().forEach(d -> parts.put("[작성] " + BizCheckService.titleOf(d.path()) + ":", String.join("\n", nz(d.pages()))));
            return parts;
        }

        /** 보이는 글 밖(설계도, CSV)에 나온 ID 접두어 */
        private java.util.Set<String> knownIds() {
            List<String> texts = new ArrayList<>();
            texts.add(StageCallService.json(bp));
            BizNumbersService.csvFiles(bp).forEach(f -> texts.add(f.content()));
            return TextIntegrityService.prefixesIn(texts.toArray(String[]::new));
        }

        /** 글 깨짐이 든 문서의 순번(설명과 요구사항이 깨졌으면 문서만 고쳐서는 안 되므로 null) */
        private List<Integer> brokenDocs() {
            java.util.Set<String> prefixes = new java.util.LinkedHashSet<>(knownIds());
            prefixes.addAll(TextIntegrityService.prefixesIn(writtenParts().values().toArray(String[]::new)));
            if (!TextIntegrityService.hits(String.join("\n", nz(writing.description())) + "\n" + String.join("\n", nz(writing.requirements())) + "\n" + writing.taskFollowUp(), prefixes).isEmpty()) return null;
            List<Integer> idx = new ArrayList<>();
            for (int i = 0; i < bp.docs().size(); i++) {
                String path = bp.docs().get(i).path();
                boolean bad = writing.documents().stream().anyMatch(d -> path.equals(d.path()) && !TextIntegrityService.hits(String.join("\n", nz(d.pages())), prefixes).isEmpty());
                if (bad) idx.add(i);
            }
            return idx;
        }

        /** 작성 재시도가 글 깨짐 검사뿐이면 걸린 문서만 다시 쓴다. 그 밖이면 null */
        private BizWritingDto fixBroken(List<GenCheckResultDto> failed, String feedback) {
            if (writing == null || failed.isEmpty() || !failed.stream().allMatch(c -> TaskPipelineService.TEXT_CHECK.equals(c.name()))) return null;
            List<Integer> idx = brokenDocs();
            return idx == null || idx.isEmpty() ? null : rewriteAt(idx, feedback, writing.documents());
        }

        private String visibleText() {
            if (writing == null) return "";
            StringBuilder sb = new StringBuilder(String.join("\n", writing.description())).append('\n').append(String.join("\n", writing.requirements()));
            writing.documents().forEach(d -> d.pages().forEach(p -> sb.append('\n').append(p)));
            return sb.toString();
        }

        /** 설계도가 계획한 필요한 묶음이 이미 한도의 70% 를 넘는가: 그러면 글이 아니라 설계도(CSV·문서 계획)가 원인이다. 아니면 글이 계획보다 길게 쓰인 것이다 */
        private boolean neededPlanOver() {
            return BizPipelineService.neededPlanOver(bp, form.minutes());
        }

        private String documentText() {
            StringBuilder docText = new StringBuilder();
            writing.documents().forEach(d -> BizRecordTableService.strippedPages(d.pages()).forEach(p -> docText.append(PdfMarkdownService.plain(p)).append('\n')));
            return docText.toString();
        }

        /**
         * 작성 결과(설명·요구사항·문서)만 보는 코드 검사. 작성 직후 한 번(earlyWritingGate) 돌려 걸리면 문항·정답 쪽을 만들기 전에 작성만 다시 하고,
         * 마지막에도 같은 검사를 최종 결과로 남긴다
         */
        private List<GenCheckResultDto> writingOnlyChecks() {
            List<GenCheckResultDto> out = new ArrayList<>();
            out.add(DocKindService.check(bp, writing.documents()));
            out.add(DocKindService.voiceCheck(bp, writing.documents()));
            out.add(CompanyRosterService.check(bp, writing.documents()));
            out.addAll(BizCheckService.shapeChecks(bp, writing.documents()));
            out.add(TaskWritingService.factsCheck(bp, visibleText(), "")); // 함정 근거와 사례 근거도 설계도에서 사실 목록에 들어가므로 이 검사가 함께 본다
            List<String> pages = new ArrayList<>();
            writing.documents().forEach(doc -> doc.pages().forEach(pg -> pages.add(PdfMarkdownService.plain(pg))));
            out.add(TaskWritingService.duplicateCheck(pages, String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()), bp));
            String docText = documentText();
            out.add(TaskWritingService.metaCheck(docText));
            out.add(TextIntegrityService.check(writtenParts(), knownIds()));
            out.add(TaskWritingService.fillerCheck(docText));
            out.add(styleWarning(TaskWritingService.circularCheck(writing.documents().stream().map(doc -> BizRecordTableService.strippedPages(doc.pages()).stream().map(PdfMarkdownService::plain).collect(java.util.stream.Collectors.joining("\n"))).toList())));
            out.add(styleWarning(neededListCheck()));
            out.add(BizNumbersService.documentsCheck(bp, writing.documents()));
            out.add(BizDocDateGuardService.check(bp, writing.documents(), dateSeen));
            out.add(BizMailRequestService.check(deliverable(), bp, writing.documents()));
            // 5차 검토: 처음엔 경고로만 낸다(믿을 만하면 실패로 올린다)
            out.add(BizFairnessService.leak(writing.documents()));
            out.add(BizFairnessService.deadline(writing.documents()));
            out.add(BizFairnessService.requirementEnds(writing.requirements()));
            out.add(BizFairnessService.pastValues(bp, writing.documents()));
            out.add(BizFairnessService.terms(bp, form.trap()));
            return out;
        }

        /**
         * 작성 직후 게이트: 작성 결과만 보는 검사가 실패하면 문항·정답 쪽을 만들기 전에 작성만 한 번 다시 한다(걸린 글을 문항·정답 쪽에 쓰고 버리지 않으려고).
         * 한 번만 하고, 그래도 걸리면 평소처럼 마지막 검사가 잡아 다시 만들기 예산으로 이어진다
         */
        private void earlyWritingGate(Consumer<GenStepDto> onStep) {
            List<GenCheckResultDto> failed = writingOnlyChecks().stream().filter(GenCheckResultDto::needsRegeneration).toList();
            if (failed.isEmpty()) return;
            if (failed.stream().allMatch(c -> BizDocDateGuardService.CHECK.equals(c.name()))) {
                dateOnlyGate(onStep);
                return;
            }
            blueprintFixes.add("작성 직후 검사에 걸려 문항·정답 쪽을 만들기 전에 작성만 다시 함: " + failed.stream().map(GenCheckResultDto::name).collect(java.util.stream.Collectors.joining(", ")));
            onStep.accept(GenStepDto.of(GenStep.WRITING, STEP_WRITING + " (다시)"));
            String feedback = TaskWritingService.writerFeedback(failed, visibleText());
            boolean shapeOnly = failed.stream().allMatch(c -> BizCheckService.isShape(c.name()));
            BizWritingDto brokenFixed = fixBroken(failed, feedback);
            writing = polishStyle(brokenFixed != null ? brokenFixed : shapeOnly ? fixShape(feedback) : write(feedback));
        }

        /**
         * 날짜 검사만 걸렸을 때: 먼저 코드가 작성일과 기한을 맞춰 보고, 그래도 남으면 걸린 문서만 다시 쓴다(필요한 문서 전부를 다시 쓰지 않는다).
         * 걸린 줄 원문이 피드백에 들어 있다. 다시 쓴 뒤에도 같은 이유로 남으면 다음 검사가 경고로 내린다(BizDocDateGuardService.check)
         */
        private void dateOnlyGate(Consumer<GenStepDto> onStep) {
            writing = alignedDates(writing);
            var left = BizDocDateGuardService.problemsByPath(bp, writing.documents());
            if (left.isEmpty()) {
                blueprintFixes.add("날짜 문제를 코드가 작성일, 기한을 맞춰 고침(다시 쓰지 않음)");
                return;
            }
            List<Integer> idx = new ArrayList<>();
            StringBuilder feedback = new StringBuilder("아래 줄의 날짜가 작성일과 맞지 않는다. 그 줄만 고친다(작성일 뒤의 일은 계획이나 기한으로만 쓰고, 기한은 작성일 뒤 날짜로, 지난 일은 작성일 이전 날짜로):\n");
            for (int i = 0; i < bp.docs().size(); i++) {
                var found = left.get(bp.docs().get(i).path());
                if (found == null) continue;
                idx.add(i);
                feedback.append("- ").append(BizCheckService.titleOf(bp.docs().get(i).path())).append(": ").append(String.join(" / ", found)).append('\n');
            }
            blueprintFixes.add("날짜 문제가 남아 걸린 문서만 다시 씀: " + idx.size() + "개");
            onStep.accept(GenStepDto.of(GenStep.WRITING, STEP_WRITING + " (다시)"));
            writing = polishStyle(rewriteAt(idx, feedback.toString(), writing.documents()));
        }

        /**
         * 글꼴 글자표로 본 PDF 글자 지원 검사: 한자뿐 아니라 원문자, 화살표, 이모지도 글꼴에 없으면 저장 때 PDF 를 못 만든다.
         * 걸린 문서의 제목을 설명에 넣고(다시 쓸 문서를 찾게) 그 문서를 만든 단계만 다시 돌린다
         */
        private GenCheckResultDto pdfGlyphCheck() {
            List<String> bad = new ArrayList<>();
            java.util.Set<String> stages = new java.util.LinkedHashSet<>();
            for (var d : writing.documents()) {
                var chars = PdfHtmlService.unsupportedChars(String.join("\n", d.pages()));
                if (chars.isEmpty()) continue;
                bad.add(BizCheckService.titleOf(d.path()) + ": " + chars);
                stages.add("WRITING");
            }
            if (filler != null) {
                for (var d : FillerService.bizDocs(filler, bp)) {
                    var chars = PdfHtmlService.unsupportedChars(String.join("\n", d.pages()));
                    if (chars.isEmpty()) continue;
                    bad.add(BizCheckService.titleOf(d.path()) + ": " + chars);
                    stages.add("FILLER");
                }
            }
            if (bad.isEmpty()) return new GenCheckResultDto(PDF_GLYPH_CHECK, true, "모든 글자가 PDF 글꼴에 있습니다.");
            return new GenCheckResultDto(PDF_GLYPH_CHECK, false, "PDF 글꼴에 없는 글자가 있어 문서를 PDF 로 만들 수 없습니다(한글, 숫자, 흔한 기호만 쓰세요): " + String.join(" / ", bad))
                    .withStages(stages.toArray(String[]::new));
        }

        private List<GenCheckResultDto> preChecks(List<BizDraftDto.QuestionDraft> assembled, BizDraftDto draft) {
            List<String> problems = blueprintProblems(bp);
            List<GenCheckResultDto> out = new ArrayList<>();
            out.add(problems.isEmpty() ? new GenCheckResultDto(BLUEPRINT_CHECK, true, "설계도와 숫자표가 정합합니다.")
                    : new GenCheckResultDto(BLUEPRINT_CHECK, false, String.join(" / ", problems)));
            out.addAll(writingOnlyChecks());
            String docText = documentText();
            if (filler != null) {
                List<String> fillerTexts = FillerService.bizDocs(filler, bp).stream()
                        .map(doc -> BizRecordTableService.strippedPages(doc.pages()).stream().map(PdfMarkdownService::plain).collect(java.util.stream.Collectors.joining("\n"))).toList();
                var fillerDocs = FillerService.bizDocs(filler, bp);
                if (!fillerDocs.isEmpty()) BizCheckService.shapeChecks(fillerDocs, p -> FillerService.kindOf(bp, p)).forEach(c -> out.add(forFiller(c)));
                if (!fillerTexts.isEmpty()) {
                    out.add(forFiller(TaskWritingService.fillerCheck(String.join("\n", fillerTexts))));
                    out.add(forFiller(styleWarning(TaskWritingService.circularCheck(fillerTexts))));
                }
            }
            out.add(TaskWritingService.genMetaCheck(String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()) + "\n" + docText));
            java.util.List<String> visible = new ArrayList<>();
            writing.documents().forEach(doc -> visible.add(doc.path()));
            BizNumbersService.csvFiles(bp).forEach(f -> visible.add(f.path()));
            visible.add(deliverable().file()); // 산출물 틀은 저장할 때 만들어져 응시자에게 보인다
            if (filler != null) filler.files().forEach(f -> visible.add(f.path()));
            out.add(TaskWritingService.bizMaterialPointerCheck(bp, writing.description(), writing.requirements(),
                    questions == null ? List.of() : nz(questions.questions()).stream().map(q -> q == null || q.content() == null ? "" : q.content()).toList()));
            out.add(TaskWritingService.mentionedFilesCheck(String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()), visible));
            java.util.Map<String, String> han = new java.util.LinkedHashMap<>();
            han.put("[설계도]", StageCallService.json(bp));
            han.put("[작성]", StageCallService.json(writing));
            han.put("[문항]", StageCallService.json(questions));
            han.put("[정답]", StageCallService.json(answer));
            // 관련 적은 자료는 문서마다 따로 넣는다: 검사 설명에 "제목: " 이 붙어 flaggedPaths 가 걸린 문서만 다시 쓰게 찾는다
            if (e6 && filler != null) for (var f : filler.files()) han.put("[관련 적은 자료] " + BizCheckService.titleOf(f.path()) + ":", f.content());
            out.add(TaskWritingService.hanCheck(han));
            java.util.Map<String, String> parts = writtenParts();
            if (questions != null) {
                StringBuilder qs = new StringBuilder();
                nz(questions.questions()).forEach(q -> {
                    if (q == null) return;
                    qs.append(q.content()).append('\n');
                    nz(q.choices()).forEach(c -> qs.append(c).append('\n'));
                });
                parts.put("[문항]", qs.toString());
            }
            if (e6 && filler != null) for (var f : filler.files()) parts.put("[관련 적은 자료] " + BizCheckService.titleOf(f.path()) + ":", f.content());
            BizNumbersService.csvFiles(bp).forEach(f -> parts.put("[설계도] " + f.path() + ":", f.content()));
            out.removeIf(c -> TaskPipelineService.TEXT_CHECK.equals(c.name())); // 작성 직후 판 대신 문항, 관련 적은 자료, CSV 까지 본 판 하나만 둔다
            out.add(TextIntegrityService.check(parts, knownIds()));
            out.add(pdfGlyphCheck());
            out.add(BizQuestionService.check(bp, questions));
            out.add(BizFairnessService.reportBasis(bp, form.trap(), questions));
            out.add(BizFairnessService.nameWords(bp, String.join("\n", writing.description()) + "\n" + String.join("\n", writing.requirements()), questions));
            out.add(BizExposureService.questionCheck(bp, questions));
            out.add(BizExposureService.frameCheck(bp));
            if (e6 && filler != null) out.add(BizDensityService.check(bp, writing.documents(), FillerService.bizDocs(filler, bp)));
            out.add(AnswerChoiceService.check(assembled));
            List<String> badSources = TaskAssemblyService.bizSourceProblems(bp, writing, assembled);
            out.add(badSources.isEmpty() ? new GenCheckResultDto(SOURCE_PATH_CHECK, true, "문항 근거 경로가 모두 실제 자료입니다.")
                    : new GenCheckResultDto(SOURCE_PATH_CHECK, false, String.join(" / ", badSources)));
            if (e6) { // E6·M6: 필요한 묶음은 한도의 70% 이하, 자료 전체는 한도의 1.5배 이상
                var mats = materials(draft);
                var needed = MaterialGateService.needed(bp, mats, limits);
                out.add(needed.ok() ? needed : needed.withStages(neededPlanOver() ? "BLUEPRINT" : "WRITING"));
                out.add(MaterialGateService.neededMin(bp, mats, limits));
                out.add(MaterialGateService.evidence(bp));
                out.add(MaterialGateService.confusing(bp));
                out.add(MaterialGateService.total(bp, mats, limits));
            }
            return out;
        }
    }

    /**
     * Q2 문체 검사(사건 없이 항목만 나열)는 걸린 문장만 고쳐 쓰는 단계(polishStyle)를 거친 뒤에도 남으면 실패가 아니라 경고다.
     * 경고가 남은 과제도 저장 상태는 숨김(HIDDEN)이라 검수자가 보고 공개한다
     */
    private static GenCheckResultDto styleWarning(GenCheckResultDto c) {
        return c.ok() ? c : new GenCheckResultDto(c.name(), false, "고쳐 쓴 뒤에도 남음: " + c.detail(), GenCheckResultDto.WARN, c.stages());
    }

    /** 필요한 문서용 검사 결과를 관련 적은 문서의 것으로 바꾼다: 이름에 표시하고 다시 돌릴 단계를 관련 적은 자료로 */
    private static GenCheckResultDto forFiller(GenCheckResultDto c) {
        return new GenCheckResultDto(c.name() + FILLER_SUFFIX, c.ok(), c.detail(), c.level()).withStages("FILLER");
    }

    /** 글꼴 글자표로 PDF 를 만들 수 있는지 보는 검사 이름 */
    static final String PDF_GLYPH_CHECK = "PDF 글자 지원";
    /** 관련 적은 문서용 검사 이름 꼬리 */
    static final String FILLER_SUFFIX = " (관련 적은 문서)";

    /** 문서 하나가 모양 검사(긴 문단·시작 반복·종류별 구성·분량)를 통과하는가 */
    private static boolean shapeOk(BizDraftDto.DocDraft d, String kind) {
        var both = BizCheckService.shapeChecks(List.of(d), p -> kind);
        return !both.getFirst().needsRegeneration() && both.get(1).ok(); // 구조 경고(상한 20% 이내)는 다시 쓰지 않는다
    }

    /** 좁은 고쳐 쓰기 입력의 문서 종류와 말투 */
    private static String kindGuide(String kind) {
        if (kind == null) return "";
        var k = DocKindService.kinds().get(kind);
        String voice = k == null ? "" : k.guide().lines().filter(l -> l.startsWith("말투")).findFirst().orElse("");
        return voice.isEmpty() ? kind : kind + " / " + voice;
    }

    private static String join(String a, String b) {
        return a == null || a.isBlank() ? b : a + "\n" + b;
    }

    /** 자기 자리 사실이 빠진 문서를 다시 쓸 때 주는 말 */
    private static String missingFeedback(List<String> facts) {
        StringBuilder sb = new StringBuilder("직전 글에 아래 사실 문장이 원문 그대로 없었다(빠졌거나 고쳐 씀). 모든 사실을 한 글자도 바꾸지 않고 문단 속에 넣어 다시 쓴다(표 칸에는 넣지 않는다):\n");
        facts.forEach(f -> sb.append("- ").append(f).append('\n'));
        return sb.toString();
    }


    /** BIZ 작성 문서 호출의 입력 첫 줄(요청 글 호출과 가른다) */
    static final String DOC_CALL_MARK = "[문서 하나만 쓴다]";
    /** 자료 전체가 조금 모자랄 때 관련 적은 문서를 늘리는 최대 횟수 */
    static final int LENGTHEN_ROUNDS = 3;

}
