package com.pair.domain.taskgen.service;

import org.junit.jupiter.api.Tag;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import static com.pair.domain.taskgen.service.BizFixtures.CSV;
import static com.pair.domain.taskgen.service.BizFixtures.DOC1;
import static com.pair.domain.taskgen.service.BizFixtures.DOC2;
import static com.pair.domain.taskgen.service.BizFixtures.edit;
import static com.pair.domain.taskgen.service.BizFixtures.replaceQuestion;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.infra.ai.AiUnavailableException;

/** 일부러 망가뜨린 Draft 에서 해당 검사만 실패하는지 (실제 PdfService, 가짜 풀이 모델) */
@Tag("slow")
class BizCheckServiceTest {

    private final PdfService pdf = new PdfService();
    private final BizFixtures.FakeSolver solver = new BizFixtures.FakeSolver();

    private List<GenCheckResultDto> run(BizDraftDto d) {
        return BizCheckService.forDraft(pdf, solver, "claude-sonnet-5-5", d).stream().map(c -> c.run(d)).toList();
    }

    private List<String> failed(BizDraftDto d) {
        return run(d).stream().filter(r -> !r.ok()).map(GenCheckResultDto::name).toList();
    }

    @Test
    @DisplayName("정상 Draft 는 검사 15개를 모두 통과하고, 풀이 모델에는 선택한 모델 이름과 문서 글이 간다")
    void allPass() {
        var results = run(BizFixtures.good("c"));
        assertThat(results).hasSize(20).allMatch(GenCheckResultDto::ok, results.toString());
        assertThat(solver.lastModel).isEqualTo("claude-sonnet-5-5");
        assertThat(solver.lastPrompt).contains("자료/설문 요약.pdf (2쪽)").contains("34%가 라이트").contains("1) 34%").contains("월,요금제,가입자 수");
        assertThat(solver.calls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("풀이 모델 호출이 실패하면 품질 실패가 아니라 미확인으로 남고, 글을 다시 쓰게 하지 않는다")
    void solverOutageIsUnverifiedNotQualityFailure() {
        solver.error = new IllegalStateException("429");
        var solve = run(BizFixtures.good("c")).stream().filter(r -> r.name().equals(BizCheckService.SOLVE)).findFirst().orElseThrow();
        assertThat(solve.unverified()).isTrue();
        assertThat(solve.needsRegeneration()).isFalse();
        assertThat(solve.detail()).contains("풀이 모델 호출 실패");
    }

    @Test
    @DisplayName("E2: 판단 지점이 비었거나 선택지가 1개거나 근거 문장이 응시자 자료에 없으면 '판단 지점과 근거가 자료에 있음' 만 실패한다")
    void judgmentPoints() {
        BizDraftDto d = BizFixtures.good("c");
        assertThat(failed(edit(d, b -> b.judgmentPoints(List.of())))).containsExactly(BizCheckService.JUDGMENT);
        var one = new DevDraftDto.JudgmentPoint("정할 것", List.of("한 가지"), "응답자의 38%가 라이트 요금제 이용 의향을 밝혔습니다.");
        assertThat(failed(edit(d, b -> b.judgmentPoints(List.of(one))))).containsExactly(BizCheckService.JUDGMENT);
        var missing = new DevDraftDto.JudgmentPoint("정할 것", List.of("가", "나"), "이 문장은 자료 어디에도 없습니다 절대로");
        var r = result(edit(d, b -> b.judgmentPoints(List.of(missing))), BizCheckService.JUDGMENT);
        assertThat(r.ok()).isFalse();
        assertThat(r.level()).isEqualTo(GenCheckResultDto.FAIL);
        assertThat(r.detail()).contains("근거 문장을 응시자 자료에서 찾지 못했습니다");
        var hiddenOnly = new DevDraftDto.JudgmentPoint("정할 것", List.of("가", "나"), "결론을 밝힌다.");
        assertThat(failed(edit(d, b -> b.judgmentPoints(List.of(hiddenOnly))))).containsExactly(BizCheckService.JUDGMENT);
    }

    @Test
    @DisplayName("E3: 숨은 결함이 비었거나, 어느 문항·결론인지 없거나, 놓쳐도 답·결론이 같으면 '숨은 결함이 답·결론을 가름' 만 실패한다")
    void hiddenFlaws() {
        BizDraftDto d = BizFixtures.good("c");
        assertThat(failed(edit(d, b -> b.hiddenFlaws(List.of())))).containsExactly(BizCheckService.HIDDEN_FLAW);
        var noRef = new DevDraftDto.HiddenFlaw("결함", "문서 대조", "문항 번호 없음");
        assertThat(failed(edit(d, b -> b.hiddenFlaws(List.of(noRef))))).containsExactly(BizCheckService.HIDDEN_FLAW);
        var outOfRange = new DevDraftDto.HiddenFlaw("결함", "문서 대조", "Q9");
        assertThat(failed(edit(d, b -> b.hiddenFlaws(List.of(outOfRange))))).containsExactly(BizCheckService.HIDDEN_FLAW);
        var noVerify = new DevDraftDto.HiddenFlaw("결함", "", "Q3");
        assertThat(failed(edit(d, b -> b.hiddenFlaws(List.of(noVerify))))).containsExactly(BizCheckService.HIDDEN_FLAW);
        var byQuestion = new DevDraftDto.HiddenFlaw("결함", "문서 대조", "문항 3");
        assertThat(failed(edit(d, b -> b.hiddenFlaws(List.of(byQuestion))))).isEmpty();
        var sameConclusion = new BizDraftDto.Trap("t", BizFixtures.EVIDENCE, "시범 출시", "시범 출시");
        var onlyConclusion = new DevDraftDto.HiddenFlaw("결함", "문서 대조", "결론");
        assertThat(failed(edit(d, b -> b.trap(sameConclusion).hiddenFlaws(List.of(onlyConclusion)))))
                .containsExactly(BizCheckService.CONCLUSION, BizCheckService.HIDDEN_FLAW);
    }

    @Test
    @DisplayName("옛 형식(judgmentPoints·hiddenFlaws 필드 없음)은 읽히고, 두 검사가 warn 으로만 알린다(다시 생성하지 않음)")
    void legacyWithoutE2E3() {
        BizDraftDto legacy = edit(BizFixtures.good("c"), b -> b.judgmentPoints(null).hiddenFlaws(null));
        var notOk = run(legacy).stream().filter(r -> !r.ok()).toList();
        assertThat(notOk).extracting(GenCheckResultDto::name).containsExactly(BizCheckService.JUDGMENT, BizCheckService.HIDDEN_FLAW);
        assertThat(notOk).allSatisfy(r -> {
            assertThat(r.level()).isEqualTo(GenCheckResultDto.WARN);
            assertThat(r.needsRegeneration()).isFalse();
        });
    }

    @Test
    @DisplayName("문항의 근거 문서가 1개뿐이면 '근거 문서 2개 이상' 만 실패한다")
    void oneSource() {
        var q = BizFixtures.single("현재 이용자 중 라이트 전환 의향 비율은?", List.of("34%", "38%", "41%", "50%"), 1, DOC1 + "|2");
        BizDraftDto d = BizFixtures.good("c");
        assertThat(failed(edit(d, b -> b.questions(replaceQuestion(d, 0, q))))).containsExactly(BizCheckService.SOURCES);
    }

    @Test
    @DisplayName("같은 문서를 두 번 적거나 없는 쪽·없는 경로를 적어도 '근거 문서 2개 이상' 만 실패한다")
    void badSources() {
        BizDraftDto d = BizFixtures.good("c");
        var same = BizFixtures.single("q", List.of("a", "b", "c", "d"), 1, DOC1 + "|1", DOC1 + "|2");
        assertThat(failed(edit(d, b -> b.questions(replaceQuestion(d, 0, same))))).containsExactly(BizCheckService.SOURCES);
        var noPage = BizFixtures.single("q", List.of("a", "b", "c", "d"), 1, DOC1 + "|3", DOC2 + "|1");
        assertThat(run(edit(d, b -> b.questions(replaceQuestion(d, 0, noPage)))).stream().filter(r -> !r.ok()).map(GenCheckResultDto::detail).toList())
                .singleElement().asString().contains("없는 쪽");
        var noDoc = BizFixtures.single("q", List.of("a", "b", "c", "d"), 1, "자료/없음.pdf|1", DOC2 + "|1");
        assertThat(failed(edit(d, b -> b.questions(replaceQuestion(d, 0, noDoc))))).containsExactly(BizCheckService.SOURCES);
    }

    @Test
    @DisplayName("함정 근거 문장이 자료에 없으면 '함정 근거' 만 실패하고, 공백 차이는 무시한다")
    void trapEvidence() {
        BizDraftDto d = BizFixtures.good("c");
        assertThat(failed(edit(d, b -> b.trap(new BizDraftDto.Trap("함정", "자료 어디에도 없는 문장입니다 정말로 없어요.", "A안", "B안"))))).containsExactly(BizCheckService.TRAP);
        assertThat(failed(edit(d, b -> b.trap(new BizDraftDto.Trap("함정", "현재  이용자 설문에서는\n34%가 라이트로 옮길 의향이 있다고 답했습니다.", "A안", "B안"))))).isEmpty();
    }

    @Test
    @DisplayName("설명·요구사항에 단답형 정답 수치가 있으면 '정답 노출 없음' 만 실패한다 ('60분 동안' 은 봐준다)")
    void answerLeak() {
        BizDraftDto d = BizFixtures.good("c");
        assertThat(failed(edit(d, b -> b.description(List.of("가입자는 21080명이 늘었습니다."))))).containsExactly(BizCheckService.LEAK);
        assertThat(failed(edit(d, b -> b.description(List.of("60분 동안 자료를 분석합니다. 2000000원 규모입니다."))))).isEmpty();
    }

    @Test
    @DisplayName("CSV 의 행마다 칸 수가 다르면 'CSV 형식' 만 실패한다")
    void csvColumns() {
        BizDraftDto d = BizFixtures.good("c");
        var csv = List.of(new DevDraftDto.FileDraft(CSV, "월,요금제,가입자 수,월 요금(원)\n2026-10,베이직,62000,9900\n2026-10,라이트,0,5900\n2026-09,베이직,60000,9900\n2026-08,베이직,58000\n"));
        assertThat(failed(edit(d, b -> b.csvFiles(csv)))).containsExactly(BizCheckService.CSV);
    }

    @Test
    @DisplayName("계산식에 자료·문항에 없는 숫자를 직접 쓰면 '계산식 숫자가 자료에 있음' 만 실패한다(g25 변경안 3000)")
    void calcNumberNotInMaterials() {
        BizDraftDto d = BizFixtures.good("c");
        solver.reply = "{\"answers\": [\"1\", \"2\", \"21080\", \"2000\"]}";
        var hidden = BizFixtures.shortQ("q", "21080", "round(v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") * 0.34 + 7777 - 7777)", CSV + "|", DOC1 + "|2");
        assertThat(failed(edit(d, b -> b.questions(replaceQuestion(d, 2, hidden))))).containsExactly(BizCheckService.CALC_NUMBERS);
        assertThat(BizCheckService.calcNumbers(edit(d, b -> b.questions(replaceQuestion(d, 2, hidden))), BizFixtures.EVIDENCE).detail()).contains("Q3(7777)");
        var stated = BizFixtures.shortQ("q 7777", "21080", "round(v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") * 0.34 + 7777 - 7777)", CSV + "|", DOC1 + "|2");
        assertThat(BizCheckService.calcNumbers(edit(d, b -> b.questions(replaceQuestion(d, 2, stated))), BizFixtures.EVIDENCE).ok()).isTrue();
        var pct = BizFixtures.shortQ("q", "21080", "round(v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") * 0.34, 0)", CSV + "|", DOC1 + "|2");
        assertThat(BizCheckService.calcNumbers(edit(d, b -> b.questions(replaceQuestion(d, 2, pct))), "할인율 34%").ok()).isTrue();
        var derived = BizFixtures.shortQ("q", "21080", "round(v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") * 0.8, 0)", CSV + "|", DOC1 + "|2");
        assertThat(BizCheckService.calcNumbers(edit(d, b -> b.questions(replaceQuestion(d, 2, derived))), "본인부담률은 20퍼센트로 등록되어 있었다.").ok()).isTrue();
        assertThat(BizCheckService.calcNumbers(edit(d, b -> b.questions(replaceQuestion(d, 2, derived))), "본인부담률은 25퍼센트로 등록되어 있었다.").ok()).isFalse();
    }

    @Test
    @DisplayName("계산식 결과가 인정 답안과 다르거나 식이 허용 밖이면 '단답형 검산' 만 실패한다")
    void calcWrong() {
        BizDraftDto d = BizFixtures.good("c");
        var off = BizFixtures.shortQ("q", "20000", "round(v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") * 0.34)", CSV + "|", DOC1 + "|2");
        solver.reply = "{\"answers\": [\"1\", \"2\", \"20000\", \"2000\"]}";
        assertThat(failed(edit(d, b -> b.questions(replaceQuestion(d, 2, off))))).containsExactly(BizCheckService.CALC);
        solver.reply = "{\"answers\": [\"1\", \"2\", \"21080\", \"2000\"]}";
        var bad = BizFixtures.shortQ("q", "21080", "sqrt(4)", CSV + "|", DOC1 + "|2");
        assertThat(failed(edit(d, b -> b.questions(replaceQuestion(d, 2, bad))))).contains(BizCheckService.CALC);
        var near = BizFixtures.shortQ("q", "21100", "round(v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\") * 0.34)", CSV + "|", DOC1 + "|2");
        solver.reply = "{\"answers\": [\"1\", \"2\", \"21080\", \"2000\"]}";
        assertThat(failed(edit(d, b -> b.questions(replaceQuestion(d, 2, near))))).isEmpty();
    }

    @Test
    @DisplayName("풀이 모델이 틀리게 답하거나 호출이 실패하면 '다른 회사 모델이 풀기' 만 실패한다")
    void solverWrong() {
        BizDraftDto d = BizFixtures.good("c");
        solver.reply = "{\"answers\": [\"2\", \"2\", \"21080\", \"2000\"]}";
        var r = run(d);
        assertThat(r.stream().filter(x -> !x.ok()).map(GenCheckResultDto::name)).containsExactly(BizCheckService.SOLVE);
        assertThat(solve(r).detail()).contains("Q1");
        solver.reply = "{\"answers\": [\"2\", \"2\", \"23560\", \"2000\"]}";
        var trapped = run(d);
        assertThat(solve(trapped).ok()).isTrue();
        assertThat(solve(trapped).detail()).contains("Q1(풀이 2)").contains("Q3(풀이 23560)");
        solver.reply = "답을 모르겠습니다";
        assertThat(failed(d)).containsExactly(BizCheckService.SOLVE);
        solver.error = new AiUnavailableException("Claude 요청 한도 (429)");
        assertThat(solve(run(d)).detail()).contains("429");
    }

    @Test
    @DisplayName("형식이 틀리면 형식만 보고 나머지는 확인하지 않는다 (풀이 모델도 부르지 않는다)")
    void formatFails() {
        BizDraftDto d = BizFixtures.good("c");
        var oneDoc = edit(d, b -> b.documents(List.of(d.documents().getFirst())));
        var r = run(oneDoc);
        assertThat(r.getFirst().ok()).isFalse();
        assertThat(r.getFirst().detail()).contains("2개 이상");
        assertThat(r.subList(1, 10)).noneMatch(GenCheckResultDto::ok);
        assertThat(solver.calls.get()).isZero();

        var badPath = edit(d, b -> b.csvFiles(List.of(new DevDraftDto.FileDraft("자료/../evil.csv", "a,b\n1,2\n"))));
        assertThat(run(badPath).getFirst().detail()).contains("경로 형식");
    }

    @Test
    @DisplayName("20분 과제는 객관식 2 + 단답형 1 을 허용하고, 40분·60분은 단답형 2개가 필요하다")
    void twentyMinuteQuestionCounts() {
        BizDraftDto d = BizFixtures.good("c");
        BizDraftDto small = edit(d, b -> b.questions(d.questions().subList(0, 3)));
        assertThat(BizCheckService.formatProblem(small, pdf, 20)).isNull();
        assertThat(BizCheckService.formatProblem(small, pdf, 40)).contains("단답형이 2개");
        assertThat(BizCheckService.formatProblem(small, pdf, 60)).contains("단답형이 2개");
        BizDraftDto noShort = edit(d, b -> b.questions(d.questions().subList(0, 2)));
        assertThat(BizCheckService.formatProblem(noShort, pdf, 20)).contains("단답형이 1개");
        assertThat(BizCheckService.forDraft(pdf, solver, "m", small, 20).stream().map(c -> c.run(small)).filter(r -> !r.ok()).toList()).isEmpty();
    }

    @Test
    @DisplayName("객관식 보기·정답 수, 단답형 개수, 후속 질문 수, 체크리스트 '필수 항목' 을 확인한다")
    void formatRules() {
        BizDraftDto d = BizFixtures.good("c");
        var threeChoices = BizFixtures.single("q", List.of("a", "b", "c"), 1, DOC1 + "|1", DOC2 + "|1");
        assertThat(BizCheckService.formatProblem(edit(d, b -> b.questions(replaceQuestion(d, 0, threeChoices))), pdf)).contains("보기가 4개");
        var noCorrect = BizFixtures.single("q", List.of("a", "b", "c", "d"), 9, DOC1 + "|1", DOC2 + "|1");
        assertThat(BizCheckService.softProblem(edit(d, b -> b.questions(replaceQuestion(d, 0, noCorrect))))).contains("정답 보기가 1개");
        assertThat(BizCheckService.formatProblem(edit(d, b -> b.questions(d.questions().subList(0, 3))), pdf)).contains("단답형이 2개");
        BizDraftDto noList = new BizDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(),
                List.of("하나"), d.documents(), d.csvFiles(), d.checklist(), d.trap(), d.questions());
        assertThat(BizCheckService.formatProblem(noList, pdf)).contains("후속 질문");
        for (List<String> bad : java.util.Arrays.asList(null, List.<String>of(), List.of("하나", "둘"), List.of("하나", "둘", "셋", "넷"), List.of("하나", "둘", " "))) {
            BizDraftDto badFollowUps = new BizDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(),
                    bad, d.documents(), d.csvFiles(), d.checklist(), d.trap(), d.questions());
            assertThat(BizCheckService.formatProblem(badFollowUps, pdf)).as("후속 질문 " + bad).contains("후속 질문은 3개");
        }
        BizDraftDto noHeading = new BizDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(),
                d.followUps(), d.documents(), d.csvFiles(), "# 체크리스트", d.trap(), d.questions());
        assertThat(BizCheckService.formatProblem(noHeading, pdf)).contains("필수 항목");
    }

    @Test
    @DisplayName("한 쪽 글이 길어 PDF 쪽이 늘어도 이어 찍히니 괜찮고, 글꼴에 없는 글자(이모지)가 있으면 형식이 실패한다")
    void pdfProblems() {
        BizDraftDto d = BizFixtures.good("c");
        String longPage = "가나다라마바사 아자차카타파하 ".repeat(40).replace(" ", "\n").repeat(3);
        var tooLong = edit(d, b -> b.documents(List.of(new BizDraftDto.DocDraft(DOC1, List.of(longPage)), d.documents().get(1))));
        assertThat(BizCheckService.formatProblem(tooLong, pdf)).isNull();
        var emoji = edit(d, b -> b.documents(List.of(new BizDraftDto.DocDraft(DOC1, List.of("좋아요 😀")), d.documents().get(1))));
        assertThat(BizCheckService.formatProblem(emoji, pdf)).contains("PDF 로 만들 수 없습니다");
    }

    private GenCheckResultDto result(BizDraftDto d, String name) {
        return run(d).stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("M4 오탐 방지(v7 06): 근거 한 줄에 선택지 둘의 근거가 함께 있으면 통과하고, 한 선택지의 근거가 없으면 실패한다")
    void judgmentEvidenceOneLine() {
        BizDraftDto d = BizFixtures.good("c");
        String basis = "응답자의 38%가 라이트 요금제 이용 의향을 밝혔습니다.";
        var both = new DevDraftDto.JudgmentPoint("정할 것", List.of("시범 출시", "전면 출시"), basis, List.of(basis));
        assertThat(result(edit(d, b -> b.judgmentPoints(List.of(both))), BizCheckService.JUDGMENT).ok()).isFalse();
        String line = "응답자의 38%가 시범 출시를 원했고 전면 출시는 12%였습니다.";
        String shown = "응답자의 38%가 라이트 요금제 이용 의향을 밝혔습니다.";
        var docs = new ArrayList<>(d.documents());
        var f = docs.getFirst();
        var pg = new ArrayList<>(f.pages());
        pg.set(0, pg.getFirst() + "\n" + line);
        docs.set(0, new BizDraftDto.DocDraft(f.path(), pg));
        var ok = new DevDraftDto.JudgmentPoint("정할 것", List.of("시범 출시", "전면 출시"), shown, List.of(line));
        assertThat(result(edit(d, b -> b.documents(docs).judgmentPoints(List.of(ok))), BizCheckService.JUDGMENT).ok()).isTrue();
    }

    @Test
    @DisplayName("E3 M3: 함정 문항이 칸 하나를 읽기만 하거나 다른 문항과 같은 계산이면 '함정 문항이 자료 대조를 요구함' 만 실패한다")
    void trapQuestions() {
        BizDraftDto d = BizFixtures.good("c");
        assertThat(result(d, BizCheckService.TRAP_QUESTION).ok()).isTrue();
        var q3 = d.questions().get(2);
        var lookup = new BizDraftDto.QuestionDraft(q3.type(), q3.content(), null, List.of("62000"),
                "round(v(\"자료/매출.csv\", \"월=2026-10;요금제=베이직\", \"가입자 수\"), 0)", q3.sources(), q3.commonWrongAnswers());
        var simple = edit(d, b -> b.questions(replaceQuestion(d, 2, lookup)));
        var r = result(simple, BizCheckService.TRAP_QUESTION);
        assertThat(r.ok()).isFalse();
        assertThat(r.level()).isEqualTo(GenCheckResultDto.FAIL);
        assertThat(r.detail()).contains("Q3").contains("칸 하나");
        var q4 = d.questions().get(3);
        var same = new BizDraftDto.QuestionDraft(q4.type(), q4.content(), null, q3.accepted(), q3.calc(), q4.sources(), q4.commonWrongAnswers());
        var repeated = edit(d, b -> b.questions(replaceQuestion(d, 3, same)));
        assertThat(result(repeated, BizCheckService.TRAP_QUESTION).detail()).contains("Q3 와 Q4 가 같은 계산");
        var q2 = d.questions().get(1);
        var copied = new BizDraftDto.QuestionDraft(q2.type(), q2.content(), List.of(new BizDraftDto.Choice("응답자의 38%가 라이트 요금제 이용 의향을 밝혔습니다.", true),
                new BizDraftDto.Choice("가", false), new BizDraftDto.Choice("나", false), new BizDraftDto.Choice("다", false)), null, null, q2.sources());
        var flaws = List.of(new DevDraftDto.HiddenFlaw("결함", "문서 대조", "Q2, Q3"));
        var lookupSingle = edit(d, b -> b.questions(replaceQuestion(d, 1, copied)).hiddenFlaws(flaws));
        assertThat(result(lookupSingle, BizCheckService.TRAP_QUESTION).detail()).contains("Q2 의 정답 보기가 자료 문장 그대로");
    }

    @Test
    @DisplayName("단답형의 흔한 오답이 인정 답안과 같거나 0.5% 안이면 '단답 오답이 인정 답안과 다름' 만 실패한다")
    void commonWrongAnswers() {
        BizDraftDto d = BizFixtures.good("c");
        assertThat(result(d, BizCheckService.WRONG_ANSWERS).ok()).isTrue();

        var q = d.questions().get(2);
        var same = BizFixtures.wrong(BizFixtures.shortQ(q.content(), "21080", q.calc(), CSV + "|", DOC1 + "|2"), "21080", "같은 값");
        assertThat(failed(edit(d, b -> b.questions(replaceQuestion(d, 2, same))))).containsExactly(BizCheckService.WRONG_ANSWERS);
        assertThat(result(edit(d, b -> b.questions(replaceQuestion(d, 2, same))), BizCheckService.WRONG_ANSWERS).detail()).contains("21080").contains("인정 답안과 같아");

        var near = BizFixtures.wrong(BizFixtures.shortQ(q.content(), "21080", q.calc(), CSV + "|", DOC1 + "|2"), "21100", "0.1% 차이");
        assertThat(failed(edit(d, b -> b.questions(replaceQuestion(d, 2, near))))).containsExactly(BizCheckService.WRONG_ANSWERS);
        var far = BizFixtures.wrong(BizFixtures.shortQ(q.content(), "21080", q.calc(), CSV + "|", DOC1 + "|2"), "21300", "1% 차이");
        assertThat(failed(edit(d, b -> b.questions(replaceQuestion(d, 2, far))))).isEmpty();

        var none = new BizDraftDto.QuestionDraft(q.type(), q.content(), q.choices(), q.accepted(), q.calc(), q.sources(), List.of());
        assertThat(result(edit(d, b -> b.questions(replaceQuestion(d, 2, none))), BizCheckService.WRONG_ANSWERS).detail()).contains("없습니다");
        var text = BizFixtures.wrong(none, "많음", "숫자 아님");
        assertThat(result(edit(d, b -> b.questions(replaceQuestion(d, 2, text))), BizCheckService.WRONG_ANSWERS).detail()).contains("숫자가 아닙니다");
    }

    @Test
    @DisplayName("3번째 후속 질문에 핵심어가 있거나 앞의 공용 질문과 같으면 '후속 질문이 과제에 맞음' 만 실패한다")
    void followUp() {
        BizDraftDto d = BizFixtures.good("c");
        assertThat(result(d, BizCheckService.FOLLOW_UP).ok()).isTrue();
        var keyword = edit(d, b -> b.followUps(List.of("직접 확인한 것은?", "채택하지 않은 제안은?", "전환율을 어떻게 검산했나요?")));
        assertThat(failed(keyword)).containsExactly(BizCheckService.FOLLOW_UP);
        assertThat(result(keyword, BizCheckService.FOLLOW_UP).detail()).contains("전환율");
        var same = edit(d, b -> b.followUps(List.of("직접 확인한 것은?", "채택하지 않은 제안은?", "채택하지 않은 제안은?")));
        assertThat(failed(same)).containsExactly(BizCheckService.FOLLOW_UP);
    }

    @Test
    @DisplayName("함정에 빠진 결론이 정답 결론과 같으면 fail(다시 생성), 다르면 통과, 필드가 없으면 warn")
    void conclusionDiffers() {
        var same = BizCheckService.conclusion(edit(BizFixtures.good("c"), b -> b.trap(new BizDraftDto.Trap("함정", "근거 문장입니다 충분히 깁니다", "보류한다.", "보류 한다"))));
        assertThat(same.ok()).isFalse();
        assertThat(same.needsRegeneration()).isTrue();
        var missing = BizCheckService.conclusion(edit(BizFixtures.good("c"), b -> b.trap(new BizDraftDto.Trap("함정", "근거 문장입니다 충분히 깁니다"))));
        assertThat(missing.ok()).isFalse();
        assertThat(missing.needsRegeneration()).isFalse();
        assertThat(BizCheckService.conclusion(BizFixtures.good("c")).ok()).isTrue();
        assertThat(failed(edit(BizFixtures.good("c"), b -> b.trap(new BizDraftDto.Trap("함정", BizFixtures.EVIDENCE, "A안", "A안"))))).containsExactly(BizCheckService.CONCLUSION);
    }

    /** 검사 목록에서 '다른 회사 모델이 풀기' 결과(순서가 바뀌어도 이름으로 찾는다) */
    private static GenCheckResultDto solve(List<GenCheckResultDto> results) {
        return results.stream().filter(x -> x.name().equals(BizCheckService.SOLVE)).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("너무 긴 문단과 같은 시작 문장 반복을 잡는다")
    void shape() {
        String longLine = "가".repeat(320);
        assertThat(BizCheckService.shapeProblem(List.of(longLine))).contains("문단이");
        StringBuilder rep = new StringBuilder();
        for (int d = 10; d < 15; d++) rep.append("- 2026-09-").append(d).append(" 김서연 대리는 항목을 확인하고 내용을 진행합니다\n");
        assertThat(BizCheckService.shapeProblem(List.of(rep.toString()))).contains("되풀이");
        assertThat(BizCheckService.shapeProblem(List.of("## 1. 안건\n- 짧은 줄 하나입니다 그리고 둘\n| 날짜 | 담당 |"))).isNull();
    }

    @Test
    @DisplayName("공문은 소제목 없이 번호 문단, 회의록 발언은 굵은 발언자로 시작")
    void kindProblem() {
        assertThat(BizCheckService.kindProblem("공문", List.of("## 내용%s1. 가%s2. 나".replace("%s", NL)))).contains("소제목");
        assertThat(BizCheckService.kindProblem("공문", List.of("1. 안내합니다%s가. 하나%s2. 다음입니다".replace("%s", NL)))).isNull();
        assertThat(BizCheckService.kindProblem("공문", List.of("안내합니다"))).contains("번호 문단");
        assertThat(BizCheckService.kindProblem("회의록", List.of("## 2. 논의 내용%s- 경영지원부 김서연은 2026-08-04 확인함".replace("%s", NL)))).contains("날짜");
        assertThat(BizCheckService.kindProblem("회의록", List.of("## 2. 논의 내용%s- 일반 줄입니다".replace("%s", NL)))).contains("굵은 발언자");
        assertThat(BizCheckService.kindProblem("회의록", List.of("## 2. 논의 내용%s- **경영지원부 박도현**: 확인함".replace("%s", NL)))).isNull();
    }

    @Test
    @DisplayName("문서 종류별 분량 상한을 넘으면 잡는다: 공문 항목 35개, 글자 수, 표 줄")
    void sizeLimits() {
        StringBuilder many = new StringBuilder("1. 안내합니다\n");
        for (int i = 2; i <= 36; i++) many.append(i).append(". 항목 ").append(i).append(" 안내합니다\n");
        assertThat(BizCheckService.kindProblem("공문", List.of(many.toString()))).contains("항목이 36개").contains("최대 12개");
        StringBuilder ok = new StringBuilder();
        for (int i = 1; i <= 8; i++) ok.append(i).append(". 항목 ").append(i).append(" 안내합니다\n");
        assertThat(BizCheckService.kindProblem("공문", List.of(ok.toString()))).isNull();
        String longBody = ("가나다라마바사아자차 ".repeat(25) + "\n").repeat(20);
        assertThat(BizCheckService.sizeProblem("공문", List.of(longBody))).contains("분량이");
        assertThat(BizCheckService.sizeProblem("보고서", List.of(longBody))).isNull();
        StringBuilder table = new StringBuilder("| 항목 | 기한 |\n|---|---|\n");
        for (int i = 0; i < 25; i++) table.append("| 항목").append(i).append(" | 2026-0").append(i % 9 + 1).append("-01 |\n");
        assertThat(BizCheckService.sizeProblem("보고서", List.of(table.toString()))).contains("표 줄");
        assertThat(DocKindService.limitOf("회의록").chars()).isGreaterThanOrEqualTo(DocKindService.limitOf("공문").chars());
        DocKindService.kinds().forEach((name, kind) -> assertThat(kind.guide()).as(name).contains("분량").contains(DocKindService.limitOf(name).chars() + "자"));
    }

    @Test
    @DisplayName("회의록 발언은 2~3문장 200자 이내: 긴 덩어리와 문장이 많은 줄을 잡는다")
    void talkLength() {
        String head = "## 2. 논의 내용\n- **배차팀 박도현**: ";
        assertThat(BizCheckService.kindProblem("회의록", List.of(head + "노선 확인함. ".repeat(10)))).contains("발언 하나가");
        assertThat(BizCheckService.kindProblem("회의록", List.of(head + "가".repeat(230)))).contains("발언 하나가");
        assertThat(BizCheckService.kindProblem("회의록", List.of(head + "노선 확인함. 시간표 수정 예정."))).isNull();
    }

    @Test
    @DisplayName("보고서 문장이 모두 사람 주어로 시작하거나 표 기한이 모두 같으면 잡는다")
    void sentenceOpenings() {
        StringBuilder people = new StringBuilder("## 3. 검토·분석\n");
        String[] names = {"윤하늘 주임이", "박도현 대리가", "이수진 과장이", "최민수 사원이", "윤하늘 주임이"};
        for (int i = 0; i < names.length; i++) people.append("- ").append(names[i]).append(" ").append(i + 3).append("월 노선 자료를 확인함\n");
        assertThat(BizCheckService.shapeProblem(List.of(people.toString()))).contains("이름 직급");
        assertThat(BizCheckService.shapeProblem(List.of("- 집행률 96%, 목표 대비 4%p 미달함\n- 노선 3개 시간표 확인함\n- 배차 간격 12분으로 정리함\n- 6월 정산액 확정함\n- 윤하늘 주임이 노선 자료를 확인함"))).isNull();
        String same = "| 항목 | 상태 | 담당 | 기한 |\n|---|---|---|---|\n| 가 | 완료 | 김 | 2026-04-30 |\n| 나 | 진행 | 이 | 2026-04-30 |\n| 다 | 예정 | 박 | 2026-04-30 |\n\n끝";
        assertThat(BizCheckService.shapeProblem(List.of(same))).contains("기한이 모두 2026-04-30");
        assertThat(BizCheckService.shapeProblem(List.of(same.replace("| 다 | 예정 | 박 | 2026-04-30", "| 다 | 예정 | 박 | 2026-05-10")))).isNull();
    }

    @Test
    @DisplayName("회의록 굵은 발언자 이름표는 문장 시작어로 세지 않지만 발언 뒤 문장의 반복은 센다")
    void speakerLabelNotCounted() {
        String[] topics = {"노선 3개 증편안을", "배차 간격 12분 조정을", "정산표 양식 개정을", "고객 문의 7건 분류를", "차량 점검 일정을"};
        StringBuilder minutes = new StringBuilder("## 2. 논의 내용\n");
        for (String t : topics) minutes.append("- **고객지원팀 박도현**: ").append(t).append(" 검토함\n");
        assertThat(BizCheckService.shapeProblem(List.of(minutes.toString()))).isNull();
        StringBuilder same = new StringBuilder("## 2. 논의 내용\n");
        for (String t : topics) same.append("- **고객지원팀 박도현**: 고객지원팀 ").append(t).append(" 검토함\n");
        assertThat(BizCheckService.shapeProblem(List.of(same.toString()))).contains("되풀이");
    }

    @Test
    @DisplayName("관련 적은 문서 분량은 종류 상한으로 줄이고 줄인 만큼 여유 있는 파일에 나눈다")
    void fillerCapByKind() {
        var bp = new com.pair.domain.taskgen.dto.BlueprintDto("t", "s", "c", "BIZ", List.of(), "상황", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(new com.pair.domain.taskgen.dto.BlueprintDto.Filler("자료/배차 안내 공문.pdf", "공문"), new com.pair.domain.taskgen.dto.BlueprintDto.Filler("자료/월간 업무 보고서.pdf", "보고서")));
        var out = FillerService.capByKind(bp, new java.util.LinkedHashMap<>(java.util.Map.of("자료/배차 안내 공문.pdf", 7000, "자료/월간 업무 보고서.pdf", 3000)));
        assertThat(out.get("자료/배차 안내 공문.pdf")).isLessThanOrEqualTo(4000);
        assertThat(out.get("자료/월간 업무 보고서.pdf")).isGreaterThan(3000);
    }
    private static final String NL = "\n";
}
