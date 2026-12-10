package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizAnswerDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BizWritingDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Order;
import com.pair.domain.taskgen.dto.CommandListDto.OrderBy;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.service.TaskPipelineServiceTest.StageAi;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 과제 생성 구조 개편 2단계(설계도에서 끝냄, 코드가 만듦)와 3단계(코드로 먼저 고침) */
class StructureRevisionTest {

    private static final com.pair.domain.taskgen.dto.TaskGenRequest BIZ_FORM = new com.pair.domain.taskgen.dto.TaskGenRequest("BIZ", "캠페인 검토", "지표 정의 차이", "SELF", 20);
    private static final com.pair.global.config.TaskGenProperties PROPS = new com.pair.global.config.TaskGenProperties(null, null, null, null, null);

    private static BlueprintDto withFacts(BlueprintDto b, List<BlueprintDto.Fact> facts) {
        return b.withPlan(facts, b.docs(), b.neededFiles(), b.fillers());
    }

    // ---- A1 ----

    @Test
    @DisplayName("A1: 부분 수정을 다 쓰고도 설계도 형식 실패가 남으면 글, 코드, 문항을 만들지 않고 설계도를 처음부터 다시 받는다(남은 재시작 예산이 있을 때)")
    void restartsBlueprintWhenFormatFailureRemains() {
        BlueprintDto good = TaskPipelineServiceTest.bizBlueprint();
        BlueprintDto bad = new BlueprintDto(good.title(), good.summary(), good.code(), good.category(), good.competencies(), good.scenario(), good.api(), good.facts(),
                good.examples(), good.flaws(), good.judgments(), good.trapKeywords(), new BlueprintDto.Conclusion("같다", "같다"), good.tables(), good.figures(), good.docs(),
                good.questionPlan(), good.cases());
        StageAi ai = new StageAi().add(BlueprintDto.class, bad).add(BlueprintDto.class, bad).add(BlueprintDto.class, bad).add(BlueprintDto.class, good)
                .add(BizWritingDto.class, TaskPipelineServiceTest.bizWriting("")).add(BizQuestionsDto.class, TaskPipelineServiceTest.bizQuestions())
                .add(BizAnswerDto.class, TaskPipelineServiceTest.bizAnswer());
        var run = new BizPipelineService(ai, PROPS).start(BIZ_FORM);
        List<List<String>> asked = new ArrayList<>();
        run.earlyRestart(problems -> {
            asked.add(problems);
            return true;
        });

        BizDraftDto draft = run.create(s -> {});

        assertThat(asked).hasSize(1);
        assertThat(asked.getFirst()).anyMatch(p -> p.contains("conclusion"));
        assertThat(ai.order.stream().filter(t -> t == BlueprintDto.class)).hasSize(4);
        assertThat(run.blueprintFixes()).anyMatch(f -> f.contains("처음부터 다시 받음"));
        assertThat(draft.title()).isEqualTo(good.title());
    }

    // ---- A2 ----

    @Test
    @DisplayName("A2: 함정 사실이 한 문서에 몰리면 결함 근거 사실 하나를 다른 필요한 문서로 옮긴다")
    void spreadsTrapFacts() {
        BlueprintDto b = TaskPipelineServiceTest.bizBlueprint();
        List<BlueprintDto.Fact> packed = b.facts().stream().map(f -> new BlueprintDto.Fact(f.text(), "자료/운영 메모.pdf")).toList();
        BlueprintDto crowded = withFacts(b, packed);
        assertThat(BizBlueprintService.trapFactProblems(crowded)).hasSize(1);

        BlueprintDto fixed = BizBlueprintService.codeFixed(crowded, 20);

        assertThat(BizBlueprintService.trapFactProblems(fixed)).isEmpty();
        assertThat(fixed.facts().stream().filter(f -> f.text().equals(TaskPipelineServiceTest.BIZ_F2)).findFirst().orElseThrow().place()).isEqualTo("자료/검토 안내.pdf");
        assertThat(BizBlueprintService.codeFixed(b, 20)).isSameAs(b);
    }

    @Test
    @DisplayName("A2: 필요한 묶음이 상한보다 많으면 근거 사실이 없는 문서를 관련 적은 자료로 내리고 그 문서의 사실은 남은 필요한 문서로 옮긴다")
    void trimsNeededFiles() {
        BlueprintDto b = TaskPipelineServiceTest.bizBlueprint();
        List<BlueprintDto.Fact> facts = new ArrayList<>(b.facts());
        facts.add(new BlueprintDto.Fact("별첨 자료는 분기마다 갱신된다.", "자료/별첨.pdf"));
        List<BlueprintDto.Doc> docs = new ArrayList<>(b.docs());
        docs.add(new BlueprintDto.Doc("자료/별첨.pdf", "별첨"));
        facts.add(new BlueprintDto.Fact("별첨 두 번째 자료도 분기마다 갱신된다.", "자료/별첨2.pdf"));
        docs.add(new BlueprintDto.Doc("자료/별첨2.pdf", "별첨"));
        BlueprintDto three = b.withPlan(facts, docs, List.of("자료/검토 안내.pdf", "자료/운영 메모.pdf", "자료/별첨.pdf", "자료/별첨2.pdf"), List.of());

        BlueprintDto fixed = BizBlueprintService.codeFixed(three, 20);

        assertThat(fixed.neededFiles()).containsExactly("자료/검토 안내.pdf", "자료/운영 메모.pdf", "자료/별첨2.pdf");
        assertThat(fixed.docs()).extracting(BlueprintDto.Doc::path).containsExactly("자료/검토 안내.pdf", "자료/운영 메모.pdf", "자료/별첨2.pdf");
        assertThat(fixed.fillers()).extracting(BlueprintDto.Filler::path).containsExactly("자료/별첨.pdf");
        assertThat(fixed.facts()).extracting(BlueprintDto.Fact::place).doesNotContain("자료/별첨.pdf");
    }

    // ---- A3 ----

    @Test
    @DisplayName("A3: 답 노출 품질 게이트가 지적한 글이 설계도 사실 문장 그대로면 재시작 예산을 쓰지 않고 그 사실만 고친다. 다른 글이면 이 경로가 아니라 지적한 단계만")
    void factLeakDoesNotRestart() {
        StageAi ai = new StageAi().add(BlueprintDto.class, TaskPipelineServiceTest.bizBlueprint()).add(BizWritingDto.class, TaskPipelineServiceTest.bizWriting(""))
                .add(BizQuestionsDto.class, TaskPipelineServiceTest.bizQuestions()).add(BizAnswerDto.class, TaskPipelineServiceTest.bizAnswer());
        var run = new BizPipelineService(ai, PROPS).start(BIZ_FORM);
        run.create(s -> {});
        String fact = TaskPipelineServiceTest.BIZ_F2;

        var onFact = new GenCheckResultDto(TaskPipelineService.LEAK_B_GATE, false, "M5 [운영 메모.pdf 문서] " + fact + " → 결론을 뺀다");
        var elsewhere = new GenCheckResultDto(TaskPipelineService.LEAK_B_GATE, false, "M5 [설명] 이 글은 사실 문장이 아니라 작성자가 덧붙인 긴 설명 문장입니다 → 고친다");

        assertThat(run.restartsFrom(List.of(onFact))).isFalse();
        assertThat(((StagedRunService<?>) run).factLeaks(List.of(onFact))).singleElement().satisfies(p -> assertThat(p).contains(fact).contains("결론"));
        assertThat(((StagedRunService<?>) run).factLeaks(List.of(elsewhere))).isEmpty();
        assertThat(run.restartsFrom(List.of(elsewhere))).isFalse();
        assertThat(run.plannedStages(List.of(elsewhere))).containsExactly("WRITING", "ANSWER"); // 작성이 다시 돌면 정답 쪽도 따라 돈다
        assertThat(run.plannedStages(List.of(onFact))).contains("BLUEPRINT", "WRITING");
    }

    // ---- A5 ----

    private static GenCheckResultDto leak(String quote) {
        return new GenCheckResultDto(TaskPipelineService.LEAK_A_GATE, false, "M5 [설명] " + quote + " → 방법을 말하지 않게 줄인다");
    }

    private static TaskPipelineService.Run<BizDraftDto> createdRun(StageAi ai) {
        var run = new BizPipelineService(ai, PROPS).start(BIZ_FORM);
        run.create(s -> {});
        return run;
    }

    private static StageAi baseAi() {
        return new StageAi().add(BlueprintDto.class, TaskPipelineServiceTest.bizBlueprint()).add(BizWritingDto.class, TaskPipelineServiceTest.bizWriting(""))
                .add(BizQuestionsDto.class, TaskPipelineServiceTest.bizQuestions()).add(BizAnswerDto.class, TaskPipelineServiceTest.bizAnswer());
    }

    @Test
    @DisplayName("A5: 설계도 사실이 아닌 문장을 답 노출이 지적하면 그 문장만 고치고 단계는 다시 만들지 않는다")
    void fixesOnlyFlaggedSentence() {
        String before = "캠페인 예산을 검토해 1페이지 기획안을 쓰세요.";
        var ai = baseAi().add(com.pair.domain.taskgen.dto.BizSentenceFixDto.class,
                new com.pair.domain.taskgen.dto.BizSentenceFixDto(List.of(new com.pair.domain.taskgen.dto.BizSentenceFixDto.Fix(before, "캠페인 예산을 살펴 1페이지 기획안을 쓰세요."))));
        var run = createdRun(ai);

        BizDraftDto fixed = run.fixLeakSentences(List.of(leak(before)));

        assertThat(fixed).isNotNull();
        assertThat(fixed.description()).contains("캠페인 예산을 살펴 1페이지 기획안을 쓰세요.").doesNotContain(before);
        assertThat(ai.order).containsOnlyOnce(com.pair.domain.taskgen.dto.BizSentenceFixDto.class).containsOnlyOnce(BlueprintDto.class);
        assertThat(run.blueprintFixes()).anyMatch(f -> f.contains("답 노출 문장 1개만 고침"));
    }

    @Test
    @DisplayName("A5: 숫자가 바뀐 고침, 설계도 사실 문장, 답 노출이 아닌 실패가 섞이면 고치지 않는다")
    void refusesUnsafeFixes() {
        String before = "캠페인 예산을 검토해 1페이지 기획안을 쓰세요.";
        var changed = baseAi().add(com.pair.domain.taskgen.dto.BizSentenceFixDto.class,
                new com.pair.domain.taskgen.dto.BizSentenceFixDto(List.of(new com.pair.domain.taskgen.dto.BizSentenceFixDto.Fix(before, "캠페인 예산을 검토해 2페이지 기획안을 쓰세요."))));
        assertThat(createdRun(changed).fixLeakSentences(List.of(leak(before)))).isNull();

        var run = createdRun(baseAi());
        assertThat(run.fixLeakSentences(List.of(leak(TaskPipelineServiceTest.BIZ_F2)))).isNull();
        var other = new GenCheckResultDto("다른 검사", false, "실패");
        assertThat(run.fixLeakSentences(List.of(leak(before), other))).isNull();
    }

    // ---- 2-B 목록 순서 ----

    private static Command list(OrderBy by, String tie) {
        return new Command("NAMES", Kind.QUERY, List.of(), "names", Output.LIST, by == null ? null : new Order(by, tie));
    }

    @Test
    @DisplayName("목록 출력 명령에 order 가 비면 설계도 실패, 값 순서면 같을 때 기준도 있어야 한다")
    void listOrderRequired() {
        assertThat(OutputCaseService.orderProblems(list(null, ""))).singleElement().satisfies(p -> assertThat(p).contains("NAMES").contains("order"));
        assertThat(OutputCaseService.orderProblems(list(OrderBy.VALUE_DESC, " "))).singleElement().satisfies(p -> assertThat(p).contains("tie"));
        assertThat(OutputCaseService.orderProblems(list(OrderBy.VALUE_DESC, "이름순"))).isEmpty();
        assertThat(OutputCaseService.orderProblems(list(OrderBy.NAME, ""))).isEmpty();
        assertThat(OutputCaseService.orderProblems(list(OrderBy.INPUT, null))).isEmpty();
    }

    @Test
    @DisplayName("요구사항 끝 순서 문장은 코드가 넣는다")
    void orderSentenceAdded() {
        assertThat(OutputCaseService.orderSentence(list(OrderBy.NAME, ""))).isEqualTo("`NAMES` 결과 목록은 이름순(문자 순서 오름차순)으로 출력합니다.");
        assertThat(OutputCaseService.orderSentence(list(OrderBy.VALUE_DESC, "이름순"))).contains("값이 큰 순서로").contains("값이 같으면 이름순");
        assertThat(OutputCaseService.orderSentence(list(OrderBy.INPUT, null))).contains("입력된 순서대로");
        CommandListDto l = new CommandListDto("Shop", "shop.Shop", null, null, null, null, null, List.of(), List.of(list(OrderBy.VALUE_ASC, "이름순")));
        assertThat(OutputCaseService.ioLines(l, List.of("기존: Shop.names(): List<String>"), List.of())).anyMatch(s -> s.startsWith("`NAMES` 결과 목록은 값이 작은 순서로"));
    }

    @Test
    @DisplayName("정답 실행 출력이 이름순, 값 순서를 어기면 걸리고 지키면 통과한다. 입력순과 값 없는 항목은 확인하지 않는다")
    void answerOutputFollowsOrder() {
        CommandListDto byName = new CommandListDto("Shop", "shop.Shop", null, null, null, null, null, List.of(), List.of(list(OrderBy.NAME, "")));
        CommandListDto byValue = new CommandListDto("Shop", "shop.Shop", null, null, null, null, null, List.of(), List.of(list(OrderBy.VALUE_DESC, "이름순")));
        CommandListDto byInput = new CommandListDto("Shop", "shop.Shop", null, null, null, null, null, List.of(), List.of(list(OrderBy.INPUT, null)));
        OutputCaseDto c = new OutputCaseDto("required_1", "NAMES", false, "", "NAMES\n", null, null);

        assertThat(OutputCaseService.orderRunProblems(byName, List.of(c), Map.of("required_1", "가방,나이프,다리\n"))).isEmpty();
        assertThat(OutputCaseService.orderRunProblems(byName, List.of(c), Map.of("required_1", "나이프,가방\n"))).singleElement().satisfies(p -> assertThat(p).contains("required_1").contains("이름순"));
        assertThat(OutputCaseService.orderRunProblems(byValue, List.of(c), Map.of("required_1", "가방 30,나이프 20,다리 20\n"))).isEmpty();
        assertThat(OutputCaseService.orderRunProblems(byValue, List.of(c), Map.of("required_1", "가방 10,나이프 20\n"))).singleElement().satisfies(p -> assertThat(p).contains("VALUE_DESC"));
        assertThat(OutputCaseService.orderRunProblems(byValue, List.of(c), Map.of("required_1", "가방,나이프\n"))).isEmpty();
        assertThat(OutputCaseService.orderRunProblems(byInput, List.of(c), Map.of("required_1", "나이프,가방\n"))).isEmpty();
        assertThat(OutputCaseService.orderRunProblems(byName, List.of(c), Map.of("required_1", "-\n"))).isEmpty();
    }

    // ---- 2-B 문항 근거 ----

    @Test
    @DisplayName("문항 근거는 코드가 정한다: 사례 근거 사실과 결함 근거 사실이 있는 문서(쪽은 그 문장이 든 쪽), 검산식이 읽는 CSV, 한 자료뿐이면 첫 표를 더한다")
    void sourcesFromBlueprint() {
        BlueprintDto b = TaskPipelineServiceTest.bizBlueprint();
        BizWritingDto w = TaskPipelineServiceTest.bizWriting("");
        var q1 = b.cases().get(0);
        var q2 = b.cases().get(1);

        assertThat(BizQuestionService.sourcesOf(b, q1, w, null)).extracting(BizDraftDto.Source::path).containsExactly("자료/검토 안내.pdf", "자료/캠페인 실적.csv");
        assertThat(BizQuestionService.sourcesOf(b, q1, w, null).getFirst().pages()).isEqualTo("1");
        var calcSources = BizQuestionService.sourcesOf(b, q2, w, "round(v(\"자료/캠페인 실적.csv\", \"월=6월\", \"전환 건수\"), 0)");
        assertThat(calcSources).extracting(BizDraftDto.Source::path).containsExactly("자료/운영 메모.pdf", "자료/캠페인 실적.csv");
        assertThat(BizQuestionService.sourceProblems(b)).isEmpty();
    }

    @Test
    @DisplayName("근거 사실이 문서 자리에 있지 않으면(설명 자리) 설계도 검사에서 실패한다")
    void sourceProblemWhenBasisNotInDocument() {
        BlueprintDto b = TaskPipelineServiceTest.bizBlueprint();
        List<BlueprintDto.Fact> facts = b.facts().stream().map(f -> f.text().equals(TaskPipelineServiceTest.BIZ_F1) ? new BlueprintDto.Fact(f.text(), "description") : f).toList();

        assertThat(BizQuestionService.sourceProblems(withFacts(b, facts))).singleElement().satisfies(p -> assertThat(p).contains("Q1"));
    }

    @Test
    @DisplayName("조립한 문항의 근거는 정답 단계가 아니라 코드가 정한다")
    void assembledQuestionsGetCodeSources() {
        BlueprintDto b = TaskPipelineServiceTest.bizBlueprint();
        var qs = BizQuestionService.assemble(b, TaskPipelineServiceTest.bizQuestions(), TaskPipelineServiceTest.bizAnswer(), TaskPipelineServiceTest.bizWriting(""));

        assertThat(qs.getFirst().sources()).extracting(BizDraftDto.Source::path).containsExactly("자료/검토 안내.pdf", "자료/캠페인 실적.csv");
        assertThat(qs.get(1).sources()).extracting(BizDraftDto.Source::path).contains("자료/운영 메모.pdf");
    }

    // ---- 2-B 추가: 틀 ----

    private static FileDraft src(String content) {
        return new FileDraft("src/shop/Cart.java", content);
    }

    @Test
    @DisplayName("추가 메서드 틀: 구현돼 있으면 본문을 TODO 예외로 바꾸고, 없으면 클래스 끝에 넣고, 이미 틀이면 그대로 둔다")
    void addedMethodStubs() {
        String api = "추가: Cart.discount(long amount): long";
        String implemented = "package shop;\n\npublic class Cart {\n    public long discount(long amount) {\n        return amount / 2;\n    }\n}\n";
        String missing = "package shop;\n\npublic class Cart {\n    public long total() {\n        return 1;\n    }\n}\n";
        String stub = "package shop;\n\npublic class Cart {\n    public long discount(long amount) {\n        throw new UnsupportedOperationException(\"TODO\");\n    }\n}\n";

        String replaced = FeatureCheckService.withStubs(List.of(api), List.of(src(implemented))).getFirst().content();
        assertThat(replaced).contains("throw new UnsupportedOperationException(\"TODO\");").doesNotContain("amount / 2");
        assertThat(FeatureCheckService.stubProblem(api, List.of(src(replaced)))).isNull();

        String added = FeatureCheckService.withStubs(List.of(api), List.of(src(missing))).getFirst().content();
        assertThat(added).contains("public long discount(long amount)").contains("throw new UnsupportedOperationException(\"TODO\");").contains("public long total()");
        assertThat(FeatureCheckService.stubProblem(api, List.of(src(added)))).isNull();

        List<FileDraft> same = List.of(src(stub));
        assertThat(FeatureCheckService.withStubs(List.of(api), same).getFirst().content()).isEqualTo(stub);
        assertThat(FeatureCheckService.withStubs(List.of("기존: Cart.total(): long"), List.of(src(implemented))).getFirst().content()).isEqualTo(implemented);
    }

    // ---- 3단계 ----

    @Test
    @DisplayName("3단계: 목록 항목이 종류 상한을 넘으면 끝 항목을 앞 항목에 합쳐 상한 안으로 맞춘다")
    void mergesTrailingItems() {
        StringBuilder page = new StringBuilder("## 점검 결과\n");
        for (int i = 1; i <= 14; i++) page.append("- 항목 ").append(i).append("을 점검했다.\n");
        assertThat(BizCheckService.sizeProblem("공문", List.of(page.toString()))).contains("항목");

        List<String> fixed = DocShapeFixService.fixed("공문", List.of(page.toString()));

        assertThat(BizCheckService.sizeProblem("공문", fixed)).isNull();
        assertThat(fixed.getFirst()).contains("항목 13을 점검했다. 항목 14을 점검했다.");
    }

    @Test
    @DisplayName("3단계: 300자를 넘는 문단은 문장 경계에서 나누고, 한 문장이 300자를 넘으면 그대로 둔다")
    void splitsLongParagraphs() {
        String sentence = "점검 기록은 담당 부서가 월말에 모아 확인했고 이상이 있으면 바로 알렸다.";
        String paragraph = (sentence + " ").repeat(12).strip();
        assertThat(BizCheckService.layoutProblem(List.of(paragraph))).contains("문단");

        List<String> fixed = DocShapeFixService.fixed("보고서", List.of(paragraph));

        assertThat(BizCheckService.layoutProblem(fixed)).isNull();
        assertThat(String.join("", fixed).replaceAll("\\s+", "")).isEqualTo(paragraph.replaceAll("\\s+", ""));

        String huge = "가".repeat(310) + ".";
        assertThat(DocShapeFixService.fixed("보고서", List.of(huge))).containsExactly(huge);
    }
}
