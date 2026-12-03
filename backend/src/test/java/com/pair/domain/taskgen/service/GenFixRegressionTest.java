package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizAnswerDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BizWritingDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import com.pair.global.config.TaskGenProperties;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 실제로 실패한 문장·구조를 쓰는 회귀 시험(AI 는 가짜) */
class GenFixRegressionTest {

    private static BlueprintDto with(BlueprintDto b, List<String> api, List<BlueprintDto.Example> examples, List<BlueprintDto.Flaw> flaws, List<BlueprintDto.Case> cases) {
        return new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), api, b.facts(), examples, flaws, b.judgments(),
                b.trapKeywords(), b.conclusion(), b.tables(), b.figures(), b.docs(), b.questionPlan(), cases);
    }

    @Test
    @DisplayName("1: BIZ 는 오답을 가르는 사례(separatedBy)를 요구하지 않는다(11·12). DEV 는 그대로 요구한다")
    void bizDoesNotNeedSeparatedBy() {
        BlueprintDto b = TaskPipelineServiceTest.bizBlueprint();
        var f = b.flaws().getFirst();
        var withWrong = new BlueprintDto.Flaw(f.what(), f.where(), f.evidence(), f.caughtBy(), "12.5", f.caughtBy());
        BlueprintDto biz = with(b, b.api(), b.examples(), List.of(withWrong), b.cases());
        assertThat(BlueprintService.problems(BlueprintService.normalized(biz, true), true)).noneMatch(p -> p.contains("가르는 사례"));

        BlueprintDto dev = TaskPipelineServiceTest.devBlueprint();
        var d = dev.flaws().getFirst();
        var devWrong = new BlueprintDto.Flaw(d.what(), d.where(), d.evidence(), d.caughtBy(), "반올림", d.caughtBy());
        assertThat(BlueprintService.problems(with(dev, dev.api(), dev.examples(), List.of(devWrong), dev.cases()), false)).anyMatch(p -> p.contains("가르는 사례"));
    }

    @Test
    @DisplayName("1: 01 의 api '추가: discount.OrderDiscount.public static long payable()' 에서 메서드 이름 payable 을 읽고, 틀 검사·호출 사례 검사가 통과한다. 사례가 없으면 예시가 든 안내를 준다")
    void addedMethodWithModifiers() {
        String api = "추가: discount.OrderDiscount.public static long payable()";
        assertThat(FeatureCheckService.addedSignature(api)[0]).isEqualTo("payable");
        var code = List.of(new DevDraftDto.FileDraft("src/discount/OrderDiscount.java",
                "package discount;\npublic class OrderDiscount {\n    public static long payable() {\n        throw new UnsupportedOperationException(\"TODO\");\n    }\n}\n"));
        assertThat(FeatureCheckService.stubProblem(api, code)).isNull();

        BlueprintDto dev = TaskPipelineServiceTest.devBlueprint();
        var called = new BlueprintDto.Case("payableNoDiscount", "할인 없이 payable() 호출", "10000", dev.cases().getFirst().basis());
        assertThat(DevBlueprintService.addedMethodCases(with(dev, List.of(api), List.of(), dev.flaws(), List.of(called, dev.cases().getFirst())))).isEmpty();
        var none = DevBlueprintService.addedMethodCases(with(dev, List.of(api), List.of(), dev.flaws(), List.of(dev.cases().getFirst())));
        assertThat(none).anyMatch(p -> p.contains("payable() 를 부르는 사례") && p.contains("예:") && p.contains("추가: 클래스.payable("));
        assertThat(TaskPromptService.blueprint(false, 40, "깊이", false)).contains("No modifiers (public, static), no package").contains("추가: OrderDiscount.payable(): long");
    }

    private static final String LONG_FACT = "지난 심사표에는 마루의 판매량 630건·운영 기간 7일·성과지수 90, 보람의 판매량 880건·운영 기간 11일·성과지수 80, 판매 성과 우세 캠페인 마루가 기록되어 있다. "
            + "운영 일지에는 가람의 운영 기간이 30일로 기록되어 있다. 운영 일지에는 나래의 운영 기간이 20일로 기록되어 있다.";

    @Test
    @DisplayName("2: 08 처럼 문장 여럿을 한 사실로 이은 설계도는 거부한다(줄바꿈·'/' 포함)")
    void blueprintRejectsMultiSentenceFacts() {
        BlueprintDto b = TaskPipelineServiceTest.bizBlueprint();
        var facts = new java.util.ArrayList<>(b.facts());
        facts.add(new BlueprintDto.Fact(LONG_FACT, b.facts().getFirst().place()));
        facts.add(new BlueprintDto.Fact("방문 200건 / 전환 8건", b.facts().getFirst().place()));
        var bad = new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), facts, b.examples(), b.flaws(), b.judgments(),
                b.trapKeywords(), b.conclusion(), b.tables(), b.figures(), b.docs(), b.questionPlan(), b.cases());
        assertThat(BlueprintService.multiSentenceFacts(bad)).hasSize(2);
        assertThat(BlueprintService.multiSentenceFacts(b)).isEmpty();
        assertThat(TaskPromptService.blueprint(true, 40, "깊이", false)).contains("Each fact is ONE sentence");
    }

    @Test
    @DisplayName("2: 글에서 문장으로 쪼개지거나 조사·부호가 조금 달라져도 같은 문장으로 보고, 숫자가 바뀌면 다른 문장이다")
    void similarSentencesMatch() {
        String written = "운영 일지에는 나래의 운영 기간은 20일로 기록되어 있다. 지난 심사표에는 마루의 판매량 630건, 운영 기간 7일, 성과지수 90, 보람의 판매량 880건, 운영 기간 11일, 성과지수 80이 적혀 있으며 판매 성과 우세 캠페인 마루가 기록되어 있다.\n"
                + "운영 일지에는 가람의 운영 기간이 30일로 기록되어 있다.";
        assertThat(GenTextService.containsLike(written, LONG_FACT)).isTrue();
        assertThat(GenTextService.containsLike(written.replace("30일", "31일"), LONG_FACT)).isFalse();
        assertThat(GenTextService.containsLike("전혀 다른 글입니다. 운영 일지는 없습니다.", LONG_FACT)).isFalse();

        BlueprintDto dev = TaskPipelineServiceTest.devBlueprint();
        var c = new BlueprintDto.Case("Q1", "상황", "x", "KPI 문서의 검산 예에는 방문 200건 → 전환 8건 → 전환율 4퍼센트가 기록돼 있다.");
        var bp = with(dev, dev.api(), dev.examples(), dev.flaws(), List.of(c));
        assertThat(TaskWritingService.basisCheck(bp, "KPI 문서의 검산 예에는 방문 200건, 전환 8건, 전환율 4퍼센트가 기록되어 있다.").ok()).isTrue();
        assertThat(TaskWritingService.basisCheck(bp, "KPI 문서의 검산 예에는 방문 200건, 전환 9건, 전환율 4퍼센트가 기록되어 있다.").ok()).isFalse();
    }

    @Test
    @DisplayName("4: 05 처럼 추가 메서드 encode() 를 부르는 예(GRID)에 대응하는 사례가 없으면 설계도 문제다")
    void addedMethodExamplesNeedCases() {
        BlueprintDto dev = TaskPipelineServiceTest.devBlueprint();
        String api = "추가: settings.LayoutParser.encode(): String";
        var examples = List.of(new BlueprintDto.Example("new LayoutParser(\"AUTO\").encode()", "\"\""), new BlueprintDto.Example("new LayoutParser(\"GRID\").encode()", "\"layout=GRID\""));
        var auto = new BlueprintDto.Case("encodesAuto", "new LayoutParser(\"AUTO\").encode()", "\"\"", "new LayoutParser(\"AUTO\").encode() → \"\"");
        var trap = new BlueprintDto.Case("encodesCompact", "new LayoutParser(\"COMPACT\").encode()", "\"layout=COMPACT\"", dev.cases().getFirst().basis());
        assertThat(DevBlueprintService.addedMethodCases(with(dev, List.of(api), examples, dev.flaws(), List.of(auto, trap, dev.cases().getFirst())))).isEmpty();
        assertThat(DevBlueprintService.addedMethodCases(with(dev, List.of(api), examples, dev.flaws(), List.of(auto, dev.cases().getFirst()))))
                .singleElement().satisfies(p -> assertThat(p).contains("encode()").contains("예시를 되풀이하는 사례뿐"));
        var grid = new BlueprintDto.Case("encodesGrid", "new LayoutParser(\"GRID\").encode()", "\"layout=GRID\"", "new LayoutParser(\"GRID\").encode() → \"layout=GRID\"");
        var two = DevBlueprintService.addedMethodCases(with(dev, List.of(api), examples, dev.flaws(), List.of(auto, grid, trap, dev.cases().getFirst())));
        assertThat(two).hasSize(1);
        assertThat(two.getFirst()).contains("2개").contains("되풀이");
        var other = new BlueprintDto.Case("encodesBlank", "new LayoutParser(\"X\").encode()", "\"\"", "new LayoutParser(\"X\").encode() → \"\"");
        var none = DevBlueprintService.addedMethodCases(with(dev, List.of(api), examples, dev.flaws(), List.of(other, dev.cases().getFirst())));
        assertThat(none).hasSize(1);
        assertThat(none.getFirst()).contains("AUTO").contains("사례(cases)가 없습니다");
        assertThat(TaskPromptService.blueprint(false, 40, "깊이", false)).contains("behaviour without a case is not checked by hidden tests");
        assertThat(TaskPromptService.answerDev(40)).contains("missing from the visible description·requirements");
    }

    @Test
    @DisplayName("5: 10 처럼 계산식이 있어도 정답이 CSV 칸 하나와 같은 값이면 '함정 문항이 자료 대조를 요구함' 실패이고 설계도로 보낸다. 점검 프롬프트에 함정을 풀어 주는 정의가 들어 있다")
    void trapAnswerEqualsCsvCell() {
        BizDraftDto d = BizFixtures.good("c");
        var q3 = d.questions().get(2); // CSV 에 62000 이 있다: 62000 - 5500 + 5500 처럼 꾸며도 값은 칸 그대로
        var disguised = new BizDraftDto.QuestionDraft(q3.type(), q3.content(), List.of(), List.of("62000"),
                "round(v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") - (5000 + 500) + (5000 + 500), 0)", q3.sources(), q3.commonWrongAnswers());
        var qs = new java.util.ArrayList<>(d.questions());
        qs.set(2, disguised);
        var edited = new BizDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(), d.followUps(), d.documents(), d.csvFiles(),
                d.checklist(), d.trap(), qs, d.difficulty(), d.competencies(), d.trapKeywords(), d.judgmentPoints(), d.hiddenFlaws());
        var r = BizCheckService.trapQuestions(edited, "", new BizTableService(d.csvFiles()));
        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("Q3").contains(BizCheckService.CELL_SAME);
        assertThat(r.stages()).containsExactly("BLUEPRINT");
        assertThat(BizPipelineService.owners(new GenCheckResultDto(BizCheckService.TRAP_QUESTION, false, r.detail(), r.level(), r.stages()))).containsExactly(Stage.BLUEPRINT);
        assertThat(BizCheckService.trapQuestions(d, "", new BizTableService(d.csvFiles())).ok()).isTrue();
        assertThat(BizPipelineService.owners(new GenCheckResultDto(BizCheckService.TRAP_QUESTION, false, "Q2 는 자료 칸 하나를 그대로 읽는 문항입니다"))).containsExactly(Stage.ANSWER);
        // 계산한 값이 계산식이 읽지 않는 다른 칸과 우연히 같으면 통과(62000 - 60000 + 7900 = 9900 은 '월 요금' 칸과 같지만 그 칸을 읽지 않음)
        var q4 = d.questions().get(3);
        var coincidence = new BizDraftDto.QuestionDraft(q4.type(), q4.content(), List.of(), List.of("9900"), q4.calc() + " + 7900", q4.sources(), q4.commonWrongAnswers());
        var qs2 = new java.util.ArrayList<>(d.questions());
        qs2.set(3, coincidence);
        var other = new BizDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(), d.followUps(), d.documents(), d.csvFiles(),
                d.checklist(), d.trap(), qs2, d.difficulty(), d.competencies(), d.trapKeywords(), d.judgmentPoints(), d.hiddenFlaws());
        assertThat(BizCheckService.trapQuestions(other, "", new BizTableService(d.csvFiles())).ok()).isTrue();
        assertThat(TaskPromptService.e6Blueprint(true, 40)).contains("Document-type words never separate needed from filler");
        assertThat(TaskPromptService.WRITING_BIZ_DOC).contains("never copy CSV rows");

        String leak = TaskPromptService.check("blueprint-leak");
        assertThat(leak).contains("회사 정의 기록은 위반이 아닙니다").contains("함정의 정답 해석").contains("계산 절차");
        assertThat(TaskPromptService.check("leak-biz")).contains("회사 정의 기록").contains("빼서 구한다");
    }

    @Test
    @DisplayName("g29: CSV 는 짧은 값 표: 30자 넘는 글 칸은 설계도부터 다시(필요한 CSV 전체 20% 는 설계도 검사가 본다)")
    void csvMustBeCompactValueTable() {
        BizDraftDto d = BizFixtures.good("c");
        assertThat(BizCheckService.csvSize(d).ok()).isTrue();
        String memo = "월,요금제,가입자 수,확인 기록\n2026-10,베이직,62000,담당자가 원장 대조 자료와 회신 시각을 확인하고 마감했으며 누락 항목은 다시 요청했다\n";
        var withMemo = BizFixtures.edit(d, b -> b.csvFiles(List.of(new DevDraftDto.FileDraft("자료/매출.csv", memo))));
        var r = BizCheckService.csvSize(withMemo);
        assertThat(r.ok()).isFalse();
        assertThat(r.stages()).containsExactly("BLUEPRINT");
        assertThat(r.detail()).contains("칸");
        StringBuilder big = new StringBuilder("월,요금제,가입자 수,월 요금\n");
        for (int i = 0; i < 200; i++) big.append("2026-10,베이직").append(i).append(",62000,9900\n");
        var tooBig = BizFixtures.edit(d, b -> b.csvFiles(List.of(new DevDraftDto.FileDraft("자료/매출.csv", big.toString()))));
        assertThat(BizCheckService.csvSize(tooBig).ok()).isTrue(); // 전체 크기는 설계도 검사(csvBudgetProblems)가 본다
        assertThat(TaskPromptService.bizBlueprint(40, "", true)).contains("A CSV is a compact value table").doesNotContain("from the CSV rows and real records");
        assertThat(TaskPromptService.devBlueprint(60, "", true)).contains("No case checks a judgment option");
    }

    @Test
    @DisplayName("g26: 문서 하나가 CSV 숫자 절반 이상을 옮겨 적으면 경고(쉼표 표기도 같은 값), 설계도는 계산 예시와 한 문서 풀이를 막는다")
    void documentCopiesCsv() {
        BizDraftDto d = BizFixtures.good("c");
        assertThat(BizCheckService.csvCopy(d).ok()).isTrue();
        var docs = new java.util.ArrayList<>(d.documents());
        docs.add(new BizDraftDto.DocDraft("자료/결재 묶음.pdf", List.of("10월 베이직 가입자는 62,000명, 9월은 60000명이었다. 월 요금은 9,900원이다.")));
        var copied = new BizDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(), d.followUps(), docs, d.csvFiles(),
                d.checklist(), d.trap(), d.questions(), d.difficulty(), d.competencies(), d.trapKeywords(), d.judgmentPoints(), d.hiddenFlaws());
        var r = BizCheckService.csvCopy(copied);
        assertThat(r.ok()).isFalse();
        assertThat(r.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.detail()).contains("결재 묶음 3/4");
        assertThat(TaskPromptService.bizBlueprint(40, "", true)).contains("A past case never shows its own calculation").contains("No single document answers a question alone").contains("the AI would NOT pick by default").contains("Link names across documents");
    }

    @Test
    @DisplayName("NOTES 형식: 설계도·작성 프롬프트가 코드가 고른 형식을 따르게 하고, 시범 운영 반대 처리 판단을 금지한다")
    void notesFormatAndJudgmentVariety() {
        String bp = TaskPromptService.devBlueprint(40, "", true);
        assertThat(bp).contains("NOTES form:").contains("Never fall back to the").contains("Never build a judgment from")
                .contains("A쪽 시범 운영에서는 거절했고 B쪽 시범 운영에서는 받아들였다").contains("a question is left undecided in the thread");
        assertThat(TaskPromptService.WRITING_DEV).contains("record form chosen by code").contains("Not always a title");
        assertThat(TaskPromptService.WRITING_DEV).contains("Never add a record of a wrong output").contains("Keep it compact");
        assertThat(bp).contains("never the input condition that triggers the flaw");
    }

    private static final String FILLER = "담당자는 접수된 자료를 검토 중이다. 팀은 관련 부서에 의견을 요청한다. 담당자는 처리 경과가 기록되어 있지 않다고 적었다. 담당자는 확인을 마치지 않았다.";

    @Test
    @DisplayName("6: 숫자 없이 '담당자는/팀은 … 중이다·요청한다·않았다' 로 끝나는 문장이 3개 이상이면 경고하고, 사실 문장(숫자 있음)은 세지 않는다")
    void repeatedFillerWarns() {
        assertThat(TaskWritingService.repeatedFiller(FILLER)).hasSize(3);
        assertThat(TaskWritingService.repeatedFiller("담당자는 접수된 자료를 검토 중이다. 팀은 관련 부서에 의견을 요청한다.")).isEmpty();
        assertThat(TaskWritingService.repeatedFiller("운영팀은 새봄의 전환율을 1퍼센트 증가로 기록했다. 운영팀은 여름의 전환율을 1퍼센트 증가로 기록했다. 담당자는 400건을 확인했다.")).isEmpty();
        var r = TaskWritingService.fillerCheck(FILLER);
        assertThat(r.ok()).isFalse();
        assertThat(r.needsRegeneration()).isFalse();
        assertThat(TaskPromptService.WRITING_BIZ_DOC).contains("나쁜 예:").contains("좋은 예:").contains("담당자는 자료를 검토 중이다");
    }

    @Test
    @DisplayName("6: 반복 군더더기는 작성 단계에 한 번만 되돌려 보낸다(두 번째 글에도 남아 있어도 더 부르지 않는다)")
    void sendsBackToWritingOnce() {
        var ai = new TaskPipelineServiceTest.StageAi().add(BlueprintDto.class, TaskPipelineServiceTest.bizBlueprint())
                .add(BizWritingDto.class, TaskPipelineServiceTest.bizWriting(" " + FILLER)).add(BizWritingDto.class, TaskPipelineServiceTest.bizWriting(" " + FILLER))
                .add(BizQuestionsDto.class, TaskPipelineServiceTest.bizQuestions()).add(BizAnswerDto.class, TaskPipelineServiceTest.bizAnswer());
        new BizPipelineService(ai, new TaskGenProperties(null, null, null, null, null)).start(new com.pair.domain.taskgen.dto.TaskGenRequest("BIZ", "캠페인 검토", "지표 정의 차이", "SELF", 20)).create(s -> {});
        assertThat(ai.order).containsExactly(BlueprintDto.class, BizWritingDto.class, BizQuestionsDto.class, BizAnswerDto.class);
        assertThat(ai.docUsers).filteredOn(u -> u.contains("되풀이됩니다")).isNotEmpty().allMatch(u -> u.startsWith(BizPipelineService.DOC_CALL_MARK))
                .anyMatch(u -> u.contains("담당자는 접수된 자료를 검토 중이다"));
    }

    @Test
    @DisplayName("7: 단독 풀이 결과는 항상 경고(warn)라 다시 생성하지 않고, report 에는 놓침·잡음·건너뜀(이유)·확인 못 함(이유)로 남는다")
    void soloOutcomeIsRecordedAndNeverGates() {
        var skipped = SoloSolveService.skipped("다른 검사가 실패해 돌리지 않음");
        var caught = new GenCheckResultDto(SoloSolveService.NAME, true, "참고: AI 단독 풀이(m)가 숨은 결함을 잡았어요(1번 모두 숨은 테스트 통과).", GenCheckResultDto.WARN);
        var missed = new GenCheckResultDto(BizSoloSolveService.NAME, true, "참고: AI 단독 풀이가 숨은 결함을 지나쳤어요. 자료를 그대로 받고 낸 답이 함정 문항에서 틀렸어요: Q1(AI 답 2, 정답 1)", GenCheckResultDto.WARN);
        var error = new GenCheckResultDto(SoloSolveService.NAME, true, "AI 단독 풀이를 확인하지 못했어요(모델 호출 실패: timeout)", GenCheckResultDto.WARN);
        for (var c : List.of(skipped, caught, missed, error)) assertThat(c.needsRegeneration()).isFalse();

        assertThat(GenReportService.soloOutcome(List.of(skipped))).containsEntry("status", "skipped").containsEntry("reason", "다른 검사가 실패해 돌리지 않음");
        assertThat(GenReportService.soloOutcome(List.of(caught))).containsEntry("status", "caught").doesNotContainKey("reason");
        assertThat(GenReportService.soloOutcome(List.of(missed))).containsEntry("status", "missed");
        assertThat(GenReportService.soloOutcome(List.of(error))).containsEntry("status", "error");
        assertThat(GenReportService.soloOutcome(List.of(error)).get("reason").toString()).contains("모델 호출 실패: timeout");
        assertThat(GenReportService.soloOutcome(List.of())).containsEntry("status", "skipped").containsKey("reason");
    }

    @Test
    @DisplayName("7: 단독 풀이가 결함을 잡아도 과제는 통과하고(경고만), 건너뛰면 report.details.solo 에 이유가 남는다")
    void soloCaughtStillPassesAndSkipReasonIsInReport() {
        for (boolean skip : new boolean[] {false, true}) {
            var check = skip ? SoloSolveService.skipped("pair.taskgen.solo-enabled=false")
                    : new GenCheckResultDto(SoloSolveService.NAME, true, "참고: AI 단독 풀이(m)가 숨은 결함을 잡았어요(1번 모두 숨은 테스트 통과).", GenCheckResultDto.WARN);
            var ai = new TaskPipelineServiceTest.StageAi().add(com.pair.domain.taskgen.dto.ReviewResultDto.class, new com.pair.domain.taskgen.dto.ReviewResultDto(List.of()))
                    .add(com.pair.domain.taskgen.dto.AltSolutionDto.class, new com.pair.domain.taskgen.dto.AltSolutionDto(List.of(new DevDraftDto.FileDraft("src/shop/Cart.java", "package shop; class Cart {}"))));
            var run = new TaskReviewLoopTest.FakeRun(List.of(TaskGenFixtures.edit(TaskGenFixtures.good(), b -> b.description(List.of("금액을 확인하세요.")))));
            var h = new TaskReviewLoopTest.Harness(ai, run, null) {
                @Override
                protected Extra afterChecks(com.pair.domain.taskgen.dto.TaskGenRequest form, DevDraftDto draft, List<GenCheckResultDto> results) {
                    return new Extra(List.of(check), java.util.Map.of(), java.util.Map.of());
                }
            };
            var o = h.generate(TaskGenFixtures.form(), 1, s -> {});
            assertThat(o.passed()).isTrue();
            @SuppressWarnings("unchecked")
            var solo = (java.util.Map<String, Object>) h.report.details().get("solo");
            assertThat(solo).containsEntry("status", skip ? "skipped" : "caught");
            if (skip) assertThat(solo.get("reason").toString()).contains("solo-enabled=false");
        }
    }

    @Test
    @DisplayName("7: 배치 summary 의 단독 풀이 놓침 비율 한 줄은 놓침/돌린 것(놓침+잡음)이고, 안 돌았거나 확인 못 한 과제는 따로 센다")
    void batchSummaryHasSoloMissRate() {
        String[] lines = {"- 01 | DEV | passed=true | solo=missed | fail=", "- 02 | DEV | passed=true | solo=caught | fail=", "- 03 | BIZ | passed=true | solo=caught | fail=",
                "- 04 | BIZ | passed=false | solo=skipped | fail=x", "- 05 | DEV | 예외 | 12초 | boom", null};
        assertThat(TaskGenBatchLiveTest.soloLine(lines)).contains("놓침 1/3 (33%)").contains("확인 못 함 1개");
        assertThat(TaskGenBatchLiveTest.soloLine(new String[] {"- 01 | passed=false | solo=skipped"})).contains("0/0 (-)");
    }

    @Test
    @DisplayName("7: 결함 유형 목록은 단독 풀이가 놓친 유형(D5, B5)을 먼저 두고 나머지는 '쉽게 잡음'으로 표시하며, 설계도 프롬프트에 결함 배치 안내가 있다")
    void flawTypesPutMissedFirstAndPromptGuidesPlacement() {
        String types = TaskPromptService.resource("taskgen/flaw-types-dev.md") + TaskPromptService.resource("taskgen/flaw-types-biz.md");
        assertThat(types.indexOf("B5 ")).isLessThan(types.indexOf("B9 "));
        assertThat(types).contains("R1 경계 포함 여부").contains("R4 적용 순서").contains("B9 실적 정의").contains("B8 적용 순서")
                .doesNotContain("B6 단위 환산").doesNotContain("B4 부가세")
                .doesNotContain("D3 정수 넘침").doesNotContain("D4 부동소수점").doesNotContain("D7 오래된 캐시");
        assertThat(TaskPromptService.blueprint(true, 40, "깊이", false)).contains("two documents or a document and a CSV are compared").contains("a unit column that announces the trap");
    }

    private static final String CIRCULAR_DOC = "## 1. 안건\n고객경험팀은 환불 처리를 안건으로 다뤘다.\n상담 품질은 이번 점검 범위에 포함됐다.\n"
            + "이 기록은 접수, 확인, 처리 항목으로 구성됐다.\n응대 지연은 검토 항목에 포함되었다.\n3월 12일 김서연 대리가 취소 건을 분리해 정산표에 올렸다.\n";

    @Test
    @DisplayName("g33: 사건 없이 '안건으로 다뤘다·범위에 포함됐다·항목으로 구성됐다'만 되풀이하는 문서는 실패, 날짜·숫자가 든 사건 문장은 통과")
    void circularSentencesFail() {
        var r = TaskWritingService.circularCheck(List.of(CIRCULAR_DOC));
        assertThat(r.ok()).isFalse();
        assertThat(r.needsRegeneration()).isTrue();
        assertThat(BizPipelineService.owners(r)).containsExactly(Stage.WRITING);
        assertThat(TaskWritingService.writerFeedback(List.of(r), CIRCULAR_DOC)).contains("구체적 사건");
        String good = "## 1. 안건\n3월 12일 회의에서 김서연 대리가 취소 건 4건을 분리해 정산표에 올렸다.\n박준호 팀장은 환불 승인 기한을 3월 20일로 정했다.\n"
                + "6월 회의에서 배정 후보 두 곳을 다음 분기 안건으로 올렸다.\n상담팀은 응대 지연 12건의 원인을 시스템 점검 로그로 확인했다.\n";
        assertThat(TaskWritingService.circularCheck(List.of(good)).ok()).isTrue();
        assertThat(TaskWritingService.circularCheck(List.of("상담 품질은 점검 범위에 포함됐다.\n응대 지연은 검토 항목에 포함되었다.\n3월 12일 박준호 팀장이 승인했다.\n")).ok()).isTrue();
    }

    @Test
    @DisplayName("값 없이 '…를 확인함·…에게 전달함'만 적은 업무 경로 문장이 많은 보고서는 실패(library-route-schedule 보고서)")
    void routingSentencesFail() {
        String routing = "## 2. 현황\n이태민 주임이 차량 배차 시스템의 조회 항목과 운영량 열을 대조함.\n최하늘 차장이 접수 항목과 배차일지 항목의 확인 경로를 정리함.\n"
                + "정다은 주임이 거점 회신의 공간 사용 항목을 확인함.\n신청 마감일과 빈자리 확인 항목을 오수진 팀장에게 전달함.\n10월 차량 점검 결과는 세 거점의 기존 정차 위치를 유지할 수 있는 상태로 판정.\n";
        assertThat(TaskWritingService.circularCheck(List.of(routing)).ok()).isFalse();
        String events = "## 2. 현황\n10월 차량 점검 결과는 세 거점의 기존 정차 위치를 유지할 수 있는 상태로 판정.\n강변 거점은 11월 둘째 주부터 진입로 공사로 정차 위치를 옮길 예정.\n"
                + "숲길 거점 공간 사용 회신은 토요일 오전만 가능하다는 내용임.\n달빛 거점은 대기 인원이 가장 적어 현장 접수를 함께 받기로 함.\n";
        assertThat(TaskWritingService.circularCheck(List.of(events)).ok()).isTrue();
    }

    @Test
    @DisplayName("g33: 같은 문장 검사는 메일 머리 줄(보낸 사람·받는 사람·제목·날짜)과 문서 머리 정보 블록을 세지 않는다")
    void duplicateIgnoresHeaderLines() {
        String head = "보낸 사람: 김서연 대리 (고객경험팀)\n받는 사람: 박준호 팀장 (운영팀)\n제목: 3월 환불 처리 현황 공유\n날짜: 2026-03-12\n문서 종류: 보고서\n문서번호: CX-2026-031\n";
        List<String> pages = List.of("제목 줄\n" + head + "\n3월 12일 접수 건수를 확인했다.", "제목 줄\n" + head + "\n3월 13일 처리 건수를 확인했다.");
        assertThat(TaskWritingService.duplicateCheck(pages, "", null).ok()).isTrue();
        List<String> same = List.of("제목 줄\n3월 12일 접수 건수를 확인했다.", "제목 줄\n3월 12일 접수 건수를 확인했다.");
        assertThat(TaskWritingService.duplicateCheck(same, "", null).ok()).isFalse();
    }

    @Test
    @DisplayName("g33: 계산식의 반올림용 0.5와 10은 자료에 없어도 된다")
    void calcNumbersAllowRoundingConstants() {
        BizDraftDto d = BizFixtures.good("g33-round");
        var q = BizFixtures.shortQ("10월 베이직 가입자 중 전환 예상 인원은 몇 명인가요? (명)", "21080",
                "round(v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") * 0.34 - 0.5, 0) + 10 - 10", BizFixtures.CSV + "|", BizFixtures.DOC1 + "|2");
        var edited = BizFixtures.edit(d, b -> b.questions(BizFixtures.replaceQuestion(d, 2, q)));
        assertThat(BizCheckService.calcNumbers(edited, "설명 34% 설문").ok()).isTrue();
        var bad = BizFixtures.shortQ("가입자는 몇 명인가요?", "21080", "v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") * 0.37", BizFixtures.CSV + "|", BizFixtures.DOC1 + "|2");
        assertThat(BizCheckService.calcNumbers(BizFixtures.edit(d, b -> b.questions(BizFixtures.replaceQuestion(d, 2, bad))), "설명 34% 설문").ok()).isFalse();
    }

    @Test
    @DisplayName("M6: 함정 근거 사실 2개 이상이 한 문서에 몰리면 설계도 문제, 둘 이상 문서에 나누면 통과. 같은 함정 단답 3개·합산 문항도 설계도 문제")
    void trapFactsSplitAndRepeatedShorts() throws Exception {
        BlueprintDto biz = new com.fasterxml.jackson.databind.ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .readValue(TaskPromptService.BIZ_EXAMPLE, com.pair.domain.taskgen.dto.BizBlueprintDto.class).toBlueprint();
        assertThat(BizBlueprintService.trapFactProblems(biz)).isEmpty();
        assertThat(BizBlueprintService.repeatedTrapProblems(biz)).isEmpty();
        String onePlace = "자료/운영 메모.pdf";
        var facts = biz.facts().stream().map(f -> new BlueprintDto.Fact(f.text(), "description".equals(f.place()) ? f.place() : onePlace)).toList();
        BlueprintDto packed = new BlueprintDto(biz.title(), biz.summary(), biz.code(), biz.category(), biz.competencies(), biz.scenario(), biz.api(), facts, biz.examples(), biz.flaws(),
                biz.judgments(), biz.trapKeywords(), biz.conclusion(), biz.tables(), biz.figures(), biz.docs(), biz.questionPlan(), biz.cases(), biz.neededFiles(), biz.fillers());
        assertThat(BizBlueprintService.trapFactProblems(packed)).singleElement().satisfies(p -> assertThat(p).contains("한 문서에 있습니다").contains("나눠"));
        // 근거가 둘뿐이어도 한 문서에만 있으면 그 문서 하나로 풀린다(M6은 2개 이상 문서)
        var two = new java.util.ArrayList<BlueprintDto.Fact>();
        int packedTrap = 0;
        for (var f : biz.facts()) {
            boolean trap = biz.flaws().stream().anyMatch(x -> GenTextService.norm(x.evidence()).equals(GenTextService.norm(f.text())))
                    || biz.cases().stream().anyMatch(c -> !c.judgment() && GenTextService.norm(c.basis()).equals(GenTextService.norm(f.text())));
            if (trap && packedTrap++ < 2) two.add(new BlueprintDto.Fact(f.text(), onePlace));
            else if (!trap) two.add(f);
        }
        BlueprintDto twoPacked = new BlueprintDto(biz.title(), biz.summary(), biz.code(), biz.category(), biz.competencies(), biz.scenario(), biz.api(), two, biz.examples(), biz.flaws(),
                biz.judgments(), biz.trapKeywords(), biz.conclusion(), biz.tables(), biz.figures(), biz.docs(), biz.questionPlan(), biz.cases(), biz.neededFiles(), biz.fillers());
        assertThat(BizBlueprintService.trapFactProblems(twoPacked)).hasSize(1);

        // 같은 함정을 묻는 단답 3개(Q2·Q3·Q5) + Q5 = Q2 + Q3
        String ev = biz.flaws().getFirst().evidence();
        var cases = new java.util.ArrayList<>(biz.cases());
        cases.set(2, new BlueprintDto.Case("Q3", "새봄 7월 전환 실적", "300", ev, "새봄 7월 전환 실적(건)", List.of(), false));
        cases.add(new BlueprintDto.Case("Q5", "두 달 전환 실적 합계", "700", ev, "두 달 합계(건)", List.of(), false));
        BlueprintDto three = new BlueprintDto(biz.title(), biz.summary(), biz.code(), biz.category(), biz.competencies(), biz.scenario(), biz.api(), biz.facts(), biz.examples(), biz.flaws(),
                biz.judgments(), biz.trapKeywords(), biz.conclusion(), biz.tables(), biz.figures(), biz.docs(), biz.questionPlan(), cases, biz.neededFiles(), biz.fillers());
        var problems = BizBlueprintService.repeatedTrapProblems(three);
        assertThat(problems).anyMatch(p -> p.contains("같은 함정에서 나온 문항(단답·객관식)이 3개"));
        assertThat(problems).anyMatch(p -> p.contains("합산 문항"));
    }

    @Test
    @DisplayName("g33: 완성된 과제에서 같은 열 묶음을 읽는 단답이 3개 이상이면 실패(설계도부터), 답이 다른 단답의 합이면 실패. 정상 과제와 서로 다른 계산은 통과")
    void sameTrapShortsFail() {
        BizDraftDto d = BizFixtures.good("g33-trap");
        assertThat(BizCheckService.trapRepeat(d).ok()).isTrue();
        String a = "v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") * v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"월 요금(원)\")";
        String b = "v(\"자료/매출.csv\", \"월=2026-09;요금제=베이직\", \"가입자 수\") * v(\"자료/매출.csv\", \"월=2026-09;요금제=베이직\", \"월 요금(원)\")";
        String c = "v(\"자료/매출.csv\", \"월=2026-10;요금제=라이트\", \"가입자 수\") * v(\"자료/매출.csv\", \"월=2026-10;요금제=라이트\", \"월 요금(원)\") + 1";
        var qs = new java.util.ArrayList<>(d.questions());
        qs.add(BizFixtures.shortQ("10월 베이직 매출은?", "613800000", a, BizFixtures.CSV + "|", BizFixtures.DOC1 + "|1"));
        qs.add(BizFixtures.shortQ("9월 베이직 매출은?", "594000000", b, BizFixtures.CSV + "|", BizFixtures.DOC1 + "|1"));
        qs.add(BizFixtures.shortQ("10월 라이트 매출은?", "1", c, BizFixtures.CSV + "|", BizFixtures.DOC1 + "|1"));
        var r = BizCheckService.trapRepeat(BizFixtures.edit(d, x -> x.questions(qs)));
        assertThat(r.ok()).isFalse();
        assertThat(r.stages()).containsExactly("ANSWER"); // 열 묶음은 정답 쪽 계산식에서 나온다
        assertThat(r.detail()).contains("같은 함정 계산을 되풀이");
        // 합산: 2000 + 21080 = 23080
        var sumQs = new java.util.ArrayList<>(d.questions());
        sumQs.add(BizFixtures.shortQ("두 값의 합은?", "23080", "v(\"자료/매출.csv\", \"월=2026-10;요금제=라이트\", \"월 요금(원)\") * 3 + 17180", BizFixtures.CSV + "|", BizFixtures.DOC1 + "|1"));
        var sumResult = BizCheckService.trapRepeat(BizFixtures.edit(d, x -> x.questions(sumQs)));
        assertThat(sumResult.detail()).contains("합산 문항");
        assertThat(sumResult.stages()).containsExactly("BLUEPRINT"); // 합산 여부는 설계도 사례의 답에서 정해진다
        assertThat(BizCheckService.isSumOfOthers(java.util.Arrays.asList(300.0, 400.0, 700.0), 2)).isTrue();
        assertThat(BizCheckService.isSumOfOthers(java.util.Arrays.asList(300.0, 400.0, 750.0), 2)).isFalse();
    }

    @Test
    @DisplayName("g33 B11: 단답 문구가 소수 첫째 자리를 요구하는데 정답 계산이 정수(round 0)면 실패(문항 글 단계). 맞으면 통과")
    void roundWordingConflict() {
        BizDraftDto d = BizFixtures.good("g33-b11");
        String calc = "round(v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") * 0.34, 0)";
        var bad = BizFixtures.shortQ("10월 상담 보너스 비율(%)은 얼마인가요? (소수 첫째 자리까지 반올림)", "21080", calc, BizFixtures.CSV + "|", BizFixtures.DOC1 + "|2");
        var r = BizCheckService.roundWording(BizFixtures.edit(d, x -> x.questions(BizFixtures.replaceQuestion(d, 2, bad))));
        assertThat(r.ok()).isFalse();
        assertThat(r.stages()).containsExactly("QUESTIONS");
        var fine = BizFixtures.shortQ("10월 상담 보너스에 기재되는 값(원)은 얼마인가요?", "21080", calc, BizFixtures.CSV + "|", BizFixtures.DOC1 + "|2");
        assertThat(BizCheckService.roundWording(BizFixtures.edit(d, x -> x.questions(BizFixtures.replaceQuestion(d, 2, fine)))).ok()).isTrue();
        var matching = BizFixtures.shortQ("비율은? (소수 첫째 자리까지)", "21080.5", "round(v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") * 0.34, 1)", BizFixtures.CSV + "|", BizFixtures.DOC1 + "|2");
        assertThat(BizCheckService.roundWording(BizFixtures.edit(d, x -> x.questions(BizFixtures.replaceQuestion(d, 2, matching)))).ok()).isTrue();
        assertThat(TaskPromptService.resource("taskgen/flaw-types-biz.md")).contains("same number of decimals").contains("11.5");
        assertThat(TaskPromptService.QUESTIONS_BIZ).contains("Never add a rounding or digit instruction");
    }

    @Test
    @DisplayName("g33: 다시 만들 때 점검이 일부만 인용한 문장도 '고칠 문장'으로 보이고, 문장을 못 찾아도 지적된 문구를 알려 준다")
    void regenerationFeedbackShowsFlaggedPhrase() {
        String previous = "Q1. 소수 첫째 자리까지 반올림해 심사표에 기재되는 비율은 몇 퍼센트인가요?\nQ2. 새봄의 6월 전환 실적은 몇 건인가요?";
        var gate = new GenCheckResultDto(TaskPipelineService.LEAK_A_GATE, false, "M5 [문항 Q1] 소수 첫째 자리까지 반올림해 → 계산 방법을 정해 줌");
        String fb = TaskWritingService.writerFeedback(List.of(gate), previous);
        assertThat(fb).contains("고칠 문장: 소수 첫째 자리까지 반올림해 심사표에 기재되는 비율은 몇 퍼센트인가요?");
        var other = new GenCheckResultDto(TaskPipelineService.LEAK_B_GATE, false, "M5 [문항 Q9] 분모에 해당하는 값을 고려하면 → 계산법을 알려 줌");
        assertThat(TaskWritingService.writerFeedback(List.of(other), previous)).contains("지적된 문구").contains("분모에 해당하는 값을 고려하면");
        assertThat(TaskReviewService.gates(false).stream().filter(g -> g.name().startsWith("답 노출")).map(g -> g.check().resource).distinct()).hasSize(1);
        assertThat(TaskPromptService.resource("taskgen/review/leak-biz.md")).contains("판정 기준 문장").contains("같은 문구는 어느 회차에서도 같은 판정");
    }

    @Test
    @DisplayName("g33: 필요한 자료 이름 속 부서명(고객경험팀)을 요청 글이 말하면 경고로 알린다")
    void departmentInMaterialName() {
        BlueprintDto biz = new BlueprintDto("t", "s", "c", "k", List.of(), "상황", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of("자료/고객경험팀 검토 메일.pdf", "자료/지점 실적.csv"), List.of());
        var r = TaskWritingService.bizMaterialPointerCheck(biz, List.of("고객경험팀은 신규 지점의 상담 흐름을 점검한다."), List.of(), List.of());
        assertThat(r.ok()).isFalse();
        assertThat(r.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.detail()).contains("부서명 '고객경험팀'");
        assertThat(TaskWritingService.bizMaterialPointerCheck(biz, List.of("신규 지점의 상담 흐름을 점검한다."), List.of(), List.of()).ok()).isTrue();
    }

    @Test
    @DisplayName("g33: 단답 인정 답안 '800만 원'·'8,000,000원'·'70%'·'70.0' 은 채점이 정규화해 맞게 처리한다(키 확장 불필요)")
    void shortAnswerFormsAreMatchedByGrader() {
        var accepted = List.of("8000000");
        for (String a : List.of("8,000,000", "8000000원", "800만 원", "8000000.0")) assertThat(com.pair.domain.question.service.ShortAnswerMatchService.matches(a, accepted)).as(a).isTrue();
        for (String a : List.of("70%", "70.0", "70퍼센트")) assertThat(com.pair.domain.question.service.ShortAnswerMatchService.matches(a, List.of("70"))).as(a).isTrue();
    }

    @Test
    @DisplayName("g33: 새 함수 숨은 테스트가 예시를 되풀이하는 사례뿐이면 설계도 문제, 함정 입력을 지나지 않으면 경고. 프롬프트 좋은 예는 통과")
    void addedMethodNeedsTrapData() throws Exception {
        BlueprintDto ex = BlueprintService.normalized(new com.fasterxml.jackson.databind.ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .readValue(TaskPromptService.DEV_EXAMPLE, com.pair.domain.taskgen.dto.DevBlueprintDto.class).toBlueprint(), false);
        assertThat(DevBlueprintService.addedMethodCases(ex)).isEmpty();
        assertThat(CaseCheckService.addedTraps(ex).ok()).isTrue();
        var cases = ex.cases().stream().filter(c -> !c.name().equals("payableForMixedOrder")).toList();
        BlueprintDto only = new BlueprintDto(ex.title(), ex.summary(), ex.code(), ex.category(), ex.competencies(), ex.scenario(), ex.api(), ex.facts(), ex.examples(), ex.flaws(),
                ex.judgments(), ex.trapKeywords(), ex.conclusion(), ex.tables(), ex.figures(), ex.docs(), ex.questionPlan(), cases, ex.neededFiles(), ex.fillers());
        assertThat(DevBlueprintService.addedMethodCases(only)).anyMatch(p -> p.contains("payable()") && p.contains("예시를 되풀이하는 사례뿐"));
        var warn = CaseCheckService.addedTraps(only);
        assertThat(warn.ok()).isFalse();
        assertThat(warn.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(TaskPromptService.blueprint(false, 40, "깊이", false)).contains("Trap data through the added methods");
        assertThat(TaskPromptService.answerDev(40)).contains("never swap it for defaults");
    }

    @Test
    @DisplayName("g33: 숨은 테스트 입력 형식(\"10%\")이 NOTES 에만 있으면 경고, 요구사항에도 있으면 통과")
    void notesOnlyInputFormat() {
        var tests = List.of(new DevDraftDto.FileDraft("test/x/HiddenTest.java", "class H { void t() { rate(\"10%\"); rate(\"abc\"); } }"));
        var warn = CaseCheckService.notesOnlyFormats(tests, "공방 기록: 할인율은 \"10%\" 로 들어왔다", "요구사항: 할인율을 받아 결제액을 돌려준다");
        assertThat(warn.ok()).isFalse();
        assertThat(warn.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(warn.detail()).contains("10%");
        assertThat(CaseCheckService.notesOnlyFormats(tests, "공방 기록: 할인율은 \"10%\" 로 들어왔다", "요구사항 예시: rate(\"10%\")").ok()).isTrue();
    }

    @Test
    @DisplayName("g33: DEV·BIZ 프롬프트가 설명 틀 반복·고정 필러 이름·방어 코드·문서 현실감·메타 문장·오답 보기 규칙을 담는다")
    void promptsCarryG33Rules() {
        assertThat(TaskPromptService.WRITING_DEV).contains("Vary the sentence frames").contains("등록되어 있다");
        assertThat(TaskPromptService.filler(false)).contains("Operator*, Printer*").contains("this task's own domain");
        assertThat(TaskPromptService.code("깊이")).contains("Math.addExact").contains("nothing calls");
        String doc = TaskPromptService.WRITING_BIZ_DOC;
        assertThat(doc).contains("안건으로 다뤘다").contains("Real-record texture").contains("filler");
        String bp = TaskPromptService.blueprint(true, 40, "깊이", true);
        assertThat(bp).contains("filler options such as").contains("세 권역 공동").contains("At most 2 questions in total (short answer and multiple choice together")
                .contains("Trap facts live in different documents").contains("sum or difference");
        assertThat(TaskPromptService.WRITING_BIZ_BRIEF).contains("고객경험팀");
    }

    @Test
    @DisplayName("g33: 단독 풀이가 함정에 걸린 것(놓침)은 경고가 아니라 정보 등급이고 잡힘만 경고다")
    void soloMissIsInfoNotWarn() {
        var missed = new GenCheckResultDto("참고: AI 단독 풀이", true, "참고: AI 단독 풀이가 숨은 결함을 지나쳤어요", GenCheckResultDto.INFO);
        assertThat(missed.level()).isEqualTo(GenCheckResultDto.INFO);
        assertThat(missed.needsRegeneration()).isFalse();
        assertThat(new GenCheckResultDto("x", false, "d", "unknown").level()).isEqualTo(GenCheckResultDto.FAIL);
    }

    private static BlueprintDto g34Blueprint() {
        return TaskPipelineServiceTest.bizBlueprint();
    }

    private static BlueprintDto g34Copy(BlueprintDto b, List<BlueprintDto.Flaw> flaws, List<BlueprintDto.Table> tables, List<BlueprintDto.Case> cases, List<String> needed) {
        return new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), flaws, b.judgments(),
                b.trapKeywords(), b.conclusion(), tables, b.figures(), b.docs(), b.questionPlan(), cases, needed, List.of());
    }

    @Test
    @DisplayName("g34: 문서의 날짜(2026-04-12, 2026.04.12, 4월 12일, 14:30)와 문서번호 조각은 숫자표에 없어도 실패하지 않는다. 날짜 아닌 낯선 숫자는 그대로 실패")
    void datesAreNotFigures() {
        var b = g34Blueprint();
        String log = "2026-04-12 박지민이 접수 묶음을 확인했다. 2026.04.28 제휴사 회신을 받았다. 2026. 4. 29. 화면을 보냈다. 4월 29일 14:30 점검했다. 문서번호 기획-2026-0412 로 등록했다.";
        assertThat(BizNumbersService.documentsCheck(b, List.of(new BizDraftDto.DocDraft("자료/검토 안내.pdf", List.of(log)))).ok()).isTrue();
        assertThat(BizNumbersService.documentsCheck(b, List.of(new BizDraftDto.DocDraft("자료/검토 안내.pdf", List.of(log + " 합계는 9731건이었다.")))).ok()).isFalse();
        assertThat(BizBlueprintService.valueNumbers("2026-04-12 접수 400건, 2026.04.28 확인 500건")).containsExactlyInAnyOrder("400", "500");
    }

    @Test
    @DisplayName("g34: 정답 키 점검 입력에 함정(근거·기대 오답)이 들어가고 프롬프트는 간접 근거만 있는 함정을 결함으로 보지 않는다. 일관성 점검도 함정의 기대 오답을 받는다")
    void reviewsKnowTheTrap() {
        var b = g34Blueprint();
        var form = new com.pair.domain.taskgen.dto.TaskGenRequest("BIZ", "주제", "함정", "SELF", 40);
        String key = TaskReviewService.bizInput(TaskReviewService.Check.ANSWER_KEY, form, b, BizFixtures.good("g34-key"));
        assertThat(key).contains("[함정(설계도").contains("근거 문장: " + b.flaws().getFirst().evidence()).contains("함정에 빠진 기대 오답: 1");
        String consistency = TaskReviewService.bizInput(TaskReviewService.Check.CONSISTENCY, form, b, BizFixtures.good("g34-key"));
        assertThat(consistency).contains("함정에 빠진 기대 오답: 1").contains("근거 문장");
        assertThat(TaskPromptService.resource("taskgen/review/answer-key.md")).contains("함정 예외").contains("밝혀 적으라");
        assertThat(TaskPromptService.resource("taskgen/review/consistency.md")).contains("함정 때문에 생기는 숫자·표기·합계 차이");
    }

    @Test
    @DisplayName("g34: 같은 함정에서 나온 문항은 단답과 객관식을 합쳐 2개까지(5문항 중 3개 금지)")
    void sameTrapQuestionsIncludeChoices() {
        var b = g34Blueprint();
        String ev = b.flaws().getFirst().evidence();
        var three = new java.util.ArrayList<>(b.cases());
        three.set(2, new BlueprintDto.Case("Q3", "6월 여력", "부족", b.facts().get(2).text(), "6월 여력", List.of("부족", "충분", "1", "알 수 없음"), false));
        three.add(new BlueprintDto.Case("Q4", "다른 달 변화", "충분", ev, "다른 달 판정", List.of("충분", "부족", "같음", "알 수 없음"), false));
        assertThat(BizBlueprintService.repeatedTrapProblems(g34Copy(b, b.flaws(), b.tables(), three, List.of()))).anyMatch(p -> p.contains("같은 함정에서 나온 문항(단답·객관식)이 3개"));
        var two = new java.util.ArrayList<>(b.cases());
        two.add(new BlueprintDto.Case("Q4", "다른 달 변화", "충분", ev, "다른 달 판정", List.of("충분", "부족", "같음", "알 수 없음"), false));
        assertThat(BizBlueprintService.repeatedTrapProblems(g34Copy(b, b.flaws(), b.tables(), two, List.of()))).isEmpty();
        assertThat(TaskPromptService.blueprint(true, 40, "깊이", true)).contains("At most 2 questions in total");
    }

    @Test
    @DisplayName("g34: 함정 근거 문장이 제외할 항목을 CSV 열 이름 그대로 말하면 규칙 문장이다(quarterly). 출처만 말하면, 열 이름 낱말이 하나뿐이면 통과")
    void evidenceNamingColumnsIsRule() {
        var b = g34Blueprint();
        var table = new BlueprintDto.Table("자료/분기 거래표.csv", List.of("분기", "주문 건수", "취소 원주문 건수", "대체 재주문 건수"), List.of(List.of("2분기", "180", "10", "12")));
        String rule = "콘텐츠사업팀의 2분기 보고서는 취소된 원주문과 그 대체 재주문을 제외한 거래 목록을 실적 원장으로 사용했다.";
        String source = "콘텐츠사업팀의 2분기 보고서는 확정 거래 목록을 실적 원장으로 사용했다.";
        var f = b.flaws().getFirst();
        var bad = g34Copy(b, List.of(new BlueprintDto.Flaw(f.what(), f.where(), rule, f.caughtBy(), f.wrongAnswer(), null)), List.of(table), b.cases(), List.of());
        assertThat(BizBlueprintService.evidenceNamesRuleProblems(bad)).singleElement().satisfies(p -> assertThat(p).contains("열 이름 그대로"));
        var good = g34Copy(b, List.of(new BlueprintDto.Flaw(f.what(), f.where(), source, f.caughtBy(), f.wrongAnswer(), null)), List.of(table), b.cases(), List.of());
        assertThat(BizBlueprintService.evidenceNamesRuleProblems(good)).isEmpty();
        var oneWord = new BlueprintDto.Table("자료/캠페인 실적.csv", List.of("캠페인", "취소 건수"), List.of(List.of("새봄", "100")));
        var cancelled = g34Copy(b, List.of(new BlueprintDto.Flaw(f.what(), f.where(), "지난 분기 심사표의 전환 실적 칸은 결제 취소 처리된 건을 뺀 집계 시스템 값으로 채워졌다.", f.caughtBy(), f.wrongAnswer(), null)),
                List.of(oneWord), b.cases(), List.of());
        assertThat(BizBlueprintService.evidenceNamesRuleProblems(cancelled)).isEmpty();
    }

    @Test
    @DisplayName("g34: 자료 이름 검사가 부분 일치도 잡는다(이름 '서비스기획팀 결재 문서' 와 설명 '서비스기획 담당자'). 줄기가 짧은 부서명은 흔한 말이라 잡지 않는다")
    void departmentStemMatches() {
        var b = g34Blueprint();
        var named = g34Copy(b, b.flaws(), b.tables(), b.cases(), List.of("자료/서비스기획팀 결재 문서.pdf"));
        var hit = TaskWritingService.bizMaterialPointerCheck(named, List.of("서비스기획 담당자로서 10월 배송 현황을 정리하세요."), List.of(), List.of());
        assertThat(hit.ok()).isFalse();
        assertThat(hit.detail()).contains("서비스기획팀");
        assertThat(TaskWritingService.bizMaterialPointerCheck(named, List.of("담당자로서 10월 배송 현황을 정리하세요."), List.of(), List.of()).ok()).isTrue();
        var shortDept = g34Copy(b, b.flaws(), b.tables(), b.cases(), List.of("자료/운영팀 결재 문서.pdf"));
        assertThat(TaskWritingService.bizMaterialPointerCheck(shortDept, List.of("운영 담당자로서 정리하세요."), List.of(), List.of()).ok()).isTrue();
    }

    @Test
    @DisplayName("g34: 같은 '등록되어 있다' 틀이 4개 이상, 덧붙이는 부정문이 3개 이상, 빈 덧붙임 문장이 있으면 군더더기 경고. 틀이 다양한 사건 문장은 통과")
    void frameAndNegationWarn() {
        String frames = "접수 시스템에는 건수가 등록되어 있다. 정산표에는 금액이 기재되어 있다. 배송 시트에는 날짜가 입력되어 있다. 회신 메일에는 담당자가 적혀 있다.";
        assertThat(TaskWritingService.repeatedFrame(frames)).hasSize(4);
        assertThat(TaskWritingService.repeatedFrame("접수 시스템에는 건수가 등록되어 있다. 김서윤 대리가 9월 3일 정산표를 올렸다. 배송 시트의 합계는 400건이었다.")).isEmpty();
        assertThat(TaskWritingService.appendedNegations("이 금액은 참고 금액은 아니었다. 추가 요청은 남아 있지 않다. 별도 기록은 없었다.")).hasSize(3);
        assertThat(TaskWritingService.appendedNegations("추가 요청은 남아 있지 않다. 4월 전환은 400건이 아니었다. 별도 기록은 없었다.")).isEmpty();
        var r = TaskWritingService.fillerCheck(frames);
        assertThat(r.ok()).isFalse();
        assertThat(r.needsRegeneration()).isFalse();
        assertThat(r.detail()).contains("같은 틀");
        assertThat(TaskWritingService.fillerCheck("박지민은 확인한 항목을 업무 표기로 남겼다. 김서윤은 접수 번호를 회신 메일에 함께 적었다.").ok()).isFalse();
        assertThat(TaskWritingService.fillerCheck("9월 3일 김서윤 대리가 접수 묶음 12건을 정산표에 올렸다. 9월 4일 박지민이 반려 3건의 사유를 회신했다.").ok()).isTrue();
        assertThat(TaskPromptService.bizBlueprint(40, "깊이", true)).contains("Vary the sentence frame across facts").contains("never append a denial");
        assertThat(TaskPromptService.WRITING_BIZ_DOC).contains("Do not vary one fact into a frame sentence").contains("업무 표기로 남겼다");
    }

    @Test
    @DisplayName("g34: 필러 주제는 이 과제 도메인에서 고르고 고정 예시를 따라 하지 않으며, 필요한 문서 이름에도 주제어를 넣는다(g33 부서명 제한은 유지)")
    void fillerTopicAndNamePrompt() {
        String bp = TaskPromptService.bizBlueprint(40, "깊이", true);
        assertThat(bp).contains("never from a stock list of generic office topics").contains("Needed documents carry a topic word").contains("must not appear in the scenario or in any description fact")
                .contains("Plan toward the upper end");
        assertThat(bp).doesNotContain("총무팀 3분기 결재 묶음");
    }

    @Test
    @DisplayName("g34: 문서 종류별 말투. 종류 틀에 말투가 들어가고, 회의록·공문·메일이 평서체 '~다' 서술문 위주면 경고하며, 말투에 맞는 글과 보고서·정산서는 통과")
    void docKindVoice() {
        for (String kind : List.of("회의록", "보고서", "정산·대조서", "공문", "메일")) {
            assertThat(DocKindService.promptFor(kind, "한빛", "자료/예시.pdf")).as(kind).contains("말투(문장 끝맺음");
        }
        assertThat(DocKindService.promptFor("회의록", "한빛", "자료/예시.pdf")).contains("4월 정산액 104,000원 확정함");
        assertThat(DocKindService.promptFor("메일", "한빛", "자료/예시.pdf")).contains("보내 드립니다").contains("확인 부탁드립니다");
        List<String> narrative = List.of("## 2. 논의 내용\n- 김서윤 대리가 4월 정산 자료를 정리해 공유했다.\n- 박지민 과장이 제휴사 회신 내용을 설명했다.\n- 이도현 팀장이 기준 재검토 필요성을 제기했다.\n- 참석자들이 다음 회의 일정을 논의했다.\n- 최민수 대리가 접수 묶음 현황을 보고했다.");
        assertThat(DocKindService.voiceProblem("회의록", narrative)).contains("평서체").contains("개조식");
        List<String> telegraphic = List.of("## 2. 논의 내용\n- 김서윤 대리: 4월 정산 자료 정리 완료 공유함\n- 박지민 과장: 제휴사 회신 내용 설명함\n- 이도현 팀장: 기준 재검토 필요 제기함\n- 다음 회의 일정 5월 3일로 확정함\n- 접수 묶음 현황 보고 받음 12건 확인함");
        assertThat(DocKindService.voiceProblem("회의록", telegraphic)).isNull();
        List<String> mailPlain = List.of("## 본문\n안녕하세요, 정산팀 김서윤입니다.\n4월 정산 자료를 보냈다.\n접수 묶음은 12건이었다.\n반려된 건은 3건이었다.\n회신은 아직 받지 못했다.\n담당자는 내일 출장이었다.\n이상입니다. 김서윤 드림");
        assertThat(DocKindService.voiceProblem("메일", mailPlain)).contains("존댓말");
        List<String> mailPolite = List.of("## 본문\n안녕하세요, 정산팀 김서윤입니다.\n4월 정산 자료를 보내 드립니다.\n접수 묶음은 12건이었습니다.\n반려된 건은 3건입니다.\n회신은 아직 받지 못했습니다.\n이상입니다. 김서윤 드림");
        assertThat(DocKindService.voiceProblem("메일", mailPolite)).isNull();
        List<String> letter = List.of("## 내용\n1. 지급 기준을 안내한다.\n2. 대상은 가맹점이다.\n3. 신청은 5월 말까지 받는다.\n4. 문의는 담당 부서에 한다.\n5. 붙임 자료를 참고한다.");
        assertThat(DocKindService.voiceProblem("공문", letter)).contains("격식체");
        assertThat(DocKindService.voiceProblem("보고서", narrative)).isNull();
        assertThat(DocKindService.voiceProblem("정산·대조서", narrative)).isNull();
        assertThat(DocKindService.voiceProblem("회의록", List.of("- 짧은 글이다."))).isNull();
        var r = DocKindService.voiceCheck(g34Blueprint(), List.of(new BizDraftDto.DocDraft("자료/검토 안내.pdf", letter)));
        assertThat(r.ok()).isFalse();
        assertThat(r.needsRegeneration()).isFalse();
        assertThat(TaskPromptService.bizBlueprint(40, "깊이", true)).contains("Document kind and voice").contains("decided BEFORE you write the sentence")
                .contains("docs.role to exactly one of 회의록, 보고서, 정산·대조서, 공문, 메일");
        assertThat(TaskPromptService.WRITING_BIZ_DOC).contains("Voice: the input's kind guide has a \"말투\" line");
        assertThat(TaskPromptService.filler(true)).contains("Voice: the kind guide has a \"말투\" line");
    }

    private static DevDraftDto cppDraft(List<DevDraftDto.AltSolution> alts) {
        var header = new DevDraftDto.FileDraft("src/parcel/manifest.h", "#pragma once\nclass PartnerManifest {\npublic:\n    PartnerManifest(const std::vector<int>& ids);\n    long long total() const;\n};\n");
        var cpp = new DevDraftDto.FileDraft("src/parcel/manifest.cpp", "PartnerManifest::PartnerManifest(const std::vector<int>& ids) {}\nlong long PartnerManifest::total() const { return 0; }\n");
        return new DevDraftDto(null, null, null, null, null, null, null, List.of(header, cpp), List.of(), List.of(), null, null, null, List.of(), null, alts, null, null);
    }

    @Test
    @DisplayName("g36: C++ 다른 풀이가 .cpp 생성자 인자만 바꾸고 .h 를 안 내면 컴파일 전에 실패로 잡는다. .h 도 함께 내면 통과")
    void cppAltSolutionNeedsMatchingHeader() {
        String changed = "PartnerManifest::PartnerManifest(const RequestBatch& batch) {}\nlong long PartnerManifest::total() const { return 1; }\n";
        var onlyCpp = new DevDraftDto.AltSolution("다른 풀이", List.of(new DevDraftDto.FileDraft("src/parcel/manifest.cpp", changed)));
        var r = CppHeaderService.check(cppDraft(List.of(onlyCpp)));
        assertThat(r.needsRegeneration()).isTrue();
        assertThat(r.detail()).contains("다른 풀이 1").contains("PartnerManifest::PartnerManifest(const RequestBatch& batch)").contains(".h 도");

        var header = new DevDraftDto.FileDraft("src/parcel/manifest.h", "#pragma once\nclass PartnerManifest {\npublic:\n    PartnerManifest(const RequestBatch& batch);\n    long long total() const;\n};\n");
        var both = new DevDraftDto.AltSolution("다른 풀이", List.of(new DevDraftDto.FileDraft("src/parcel/manifest.cpp", changed), header));
        assertThat(CppHeaderService.check(cppDraft(List.of(both))).ok()).isTrue();

        var same = new DevDraftDto.AltSolution("다른 풀이", List.of(new DevDraftDto.FileDraft("src/parcel/manifest.cpp",
                "PartnerManifest::PartnerManifest(const std::vector<int>& values) {}\nlong long PartnerManifest::total() const { return 2; }\n")));
        assertThat(CppHeaderService.check(cppDraft(List.of(same))).ok()).isTrue();

        var usingStd = new DevDraftDto.AltSolution("다른 풀이", List.of(new DevDraftDto.FileDraft("src/parcel/manifest.cpp",
                "using namespace std;\nPartnerManifest::PartnerManifest(const vector<int>& values) {}\nlong long PartnerManifest::total() const { return 2; }\n")));
        assertThat(CppHeaderService.check(cppDraft(List.of(usingStd))).ok()).as("헤더는 std::vector, .cpp 는 vector").isTrue();
    }

    @Test
    @DisplayName("g36: C++ 번역 프롬프트에 헤더 함께 내기 규칙, 답 단계 프롬프트에 공개 시그니처 유지 규칙이 있다")
    void promptsMentionHeaderAndSignature() throws Exception {
        var f = TranslationService.class.getDeclaredField("CPP_RULES");
        f.setAccessible(true);
        assertThat((String) f.get(null)).contains("짝이 되는 .h 도 같은 묶음에 넣습니다");
        assertThat(TaskPromptService.answerDev(20)).contains("Never change the signature of any public class, constructor or method");
    }

    @Test
    @DisplayName("g36: 필요한 묶음 목표는 하한(40%)보다 맥락 한도의 10%만큼 위에서 시작한다(39.6%·37.7% 미달)")
    void srcTargetHasMarginAboveMinimum() {
        int[] r = TaskPromptService.srcRange(20, 1000); // 한도 8000자, 하한 3200자
        assertThat(r[0] + 1000).isEqualTo(4000);
        assertThat(r[1] + 1000).isLessThan(5600);
    }
}
