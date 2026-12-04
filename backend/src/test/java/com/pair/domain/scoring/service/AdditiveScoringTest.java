package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.CheckVerdict;
import com.pair.domain.scoring.service.ScoringService.ItemResult;
import com.pair.infra.ai.Judge;
import com.pair.infra.sandbox.CodeRunner;

/** 가산식 판정 합치기, 항목 점수, 대화 기록의 첨부 줄 */
class AdditiveScoringTest {

    record Stub(String name) implements Judge {
        public String model() {
            return name + "-model";
        }

        public <T> Result<T> judge(String system, String cachedPrefix, String user, Class<T> type) {
            throw new UnsupportedOperationException();
        }
    }

    static final Judge A = new Stub("claude"), B = new Stub("openai");
    static final List<Check> DEV = AdditiveRubricService.DEV;

    static Check check(String code) {
        return DEV.stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow();
    }

    static CheckVerdict v(String code, boolean shown, String... ev) {
        return new CheckVerdict(code, shown, 0, List.of(ev), "이유");
    }

    static Map<Judge, Map<String, CheckVerdict>> both(CheckVerdict a, CheckVerdict b) {
        Map<Judge, Map<String, CheckVerdict>> m = new LinkedHashMap<>();
        m.put(A, a == null ? Map.of() : Map.of(a.code(), a));
        m.put(B, b == null ? Map.of() : Map.of(b.code(), b));
        return m;
    }

    @Test
    void 모든_호출이_근거와_함께_보인다고_하면_점수를_준다() {
        CheckOutcome r = ScoringService.combineAdditive(check("A1"), both(v("A1", true, "#T01"), v("A1", true, "#T01")));
        assertThat(r.status()).isEqualTo("AWARDED");
        assertThat(r.deducted()).isZero();
        assertThat(r.evidence()).containsExactly("#T01");
    }

    @Test
    void 판정이_엇갈리면_보인_비율만큼_점수를_받는다() {
        CheckOutcome r = ScoringService.combineAdditive(check("A1"), both(v("A1", true, "#T01"), v("A1", false)));
        assertThat(r.status()).isEqualTo("SPLIT");
        assertThat(r.deducted()).isEqualTo(2); // 4점 x 1/2 = 2점을 받음
    }

    @Test
    void 보인_비율에_비례해_점수를_받고_큰_감점은_과반일_때만_깎는다() {
        Judge c = new Stub("gemini");
        Map<Judge, Map<String, CheckVerdict>> m = new LinkedHashMap<>();
        m.put(A, Map.of("A2", v("A2", true, "#T01")));
        m.put(B, Map.of("A2", v("A2", true, "#T02")));
        m.put(c, Map.of("A2", v("A2", false)));
        CheckOutcome r = ScoringService.combineAdditive(check("A2"), m);
        assertThat(r.status()).isEqualTo("SPLIT");
        assertThat(r.deducted()).isEqualTo(2); // 6점 x 2/3 = 4점을 받음
        assertThat(r.evidence()).containsExactly("#T01", "#T02");
        // 홀수 배점은 반올림: A3(3점) → 2점 받음
        Map<Judge, Map<String, CheckVerdict>> odd = new LinkedHashMap<>();
        odd.put(A, Map.of("A3", v("A3", true, "#T01")));
        odd.put(B, Map.of("A3", v("A3", true, "#T01")));
        odd.put(c, Map.of("A3", v("A3", false)));
        assertThat(ScoringService.combineAdditive(check("A3"), odd).deducted()).isEqualTo(1);
        // 3명 중 1명이면 6점 x 1/3 = 2점을 받음
        Map<Judge, Map<String, CheckVerdict>> few = new LinkedHashMap<>();
        few.put(A, Map.of("A2", v("A2", true, "#T01")));
        few.put(B, Map.of("A2", v("A2", false)));
        few.put(c, Map.of("A2", v("A2", false)));
        assertThat(ScoringService.combineAdditive(check("A2"), few).deducted()).isEqualTo(4);
        // 큰 감점: 3표 중 2표면 round(5 x 2/3) = 3점, 1표면 깎지 않음
        Map<Judge, Map<String, CheckVerdict>> pen = new LinkedHashMap<>();
        pen.put(A, Map.of("S1", v("S1", true, "#T01")));
        pen.put(B, Map.of("S1", v("S1", true, "#T01")));
        pen.put(c, Map.of("S1", v("S1", false)));
        assertThat(ScoringService.combineAdditive(check("S1"), pen).deducted()).isEqualTo(3);
        Map<Judge, Map<String, CheckVerdict>> one = new LinkedHashMap<>();
        one.put(A, Map.of("S1", v("S1", true, "#T01")));
        one.put(B, Map.of("S1", v("S1", false)));
        one.put(c, Map.of("S1", v("S1", false)));
        assertThat(ScoringService.combineAdditive(check("S1"), one).deducted()).isZero();
    }

    @Test
    void 숨은_사례_결과를_판정_입력용으로_요약한다() {
        String s = ScoringService.hiddenSummary(true, List.of(new CodeRunner.TestCase("t1", true, null, null, null), new CodeRunner.TestCase("t2", false, null, null, null)), "테스트");
        assertThat(s).contains("1/2 통과").contains("t1: 통과").contains("t2: 실패");
        assertThat(ScoringService.hiddenSummary(false, List.of(), "테스트")).contains("컴파일하지 못했");
    }

    @Test
    void 근거_없이_보인다고_하면_점수를_주지_않는다() {
        CheckOutcome r = ScoringService.combineAdditive(check("A2"), both(v("A2", true), v("A2", true)));
        assertThat(r.status()).isEqualTo("NO_EVIDENCE");
        assertThat(r.deducted()).isEqualTo(6);
    }

    @Test
    void 안_보이면_점수가_없고_판정이_빠진_모델은_안_보임으로_본다() {
        assertThat(ScoringService.combineAdditive(check("V1"), both(v("V1", false), v("V1", false))).status()).isEqualTo("NOT_SHOWN");
        CheckOutcome missing = ScoringService.combineAdditive(check("V1"), both(v("V1", true, "#T02"), null));
        assertThat(missing.status()).isEqualTo("SPLIT");
        assertThat(missing.deducted()).isEqualTo(3); // 6점 x 1/2
    }

    @Test
    void 큰_감점은_전원이면_전체_과반_미만이면_깎지_않는다() {
        CheckOutcome all = ScoringService.combineAdditive(check("S1"), both(v("S1", true, "#T03"), v("S1", true, "NOTES.md")));
        assertThat(all.status()).isEqualTo("DEDUCTED");
        assertThat(all.deducted()).isEqualTo(5);
        CheckOutcome split = ScoringService.combineAdditive(check("S1"), both(v("S1", true, "#T03"), v("S1", false)));
        assertThat(split.status()).isEqualTo("SPLIT");
        assertThat(split.deducted()).isZero();
        CheckOutcome none = ScoringService.combineAdditive(check("S3"), both(v("S3", false), v("S3", false)));
        assertThat(none.status()).isEqualTo("PASSED");
        assertThat(none.deducted()).isZero();
    }

    /** 4표(claude 2 + openai 2) 중 shown 표가 근거와 함께 보인다고 한 판정 */
    static Map<Judge, Map<String, CheckVerdict>> fourVotes(String code, int shown) {
        List<Judge> judges = List.of(A, new ScoringService.Repeated(A, 2), B, new ScoringService.Repeated(B, 2));
        Map<Judge, Map<String, CheckVerdict>> m = new LinkedHashMap<>();
        for (int i = 0; i < judges.size(); i++) {
            m.put(judges.get(i), Map.of(code, i < shown ? v(code, true, "#T01") : v(code, false)));
        }
        return m;
    }

    @Test
    void 네_표면_보인_표_수에_비례해_점수를_받는다() {
        assertThat(ScoringService.combineAdditive(check("A1"), fourVotes("A1", 1)).deducted()).isEqualTo(3); // 4점 x 1/4 = 1점을 받음
        assertThat(ScoringService.combineAdditive(check("A1"), fourVotes("A1", 2)).deducted()).isEqualTo(2);
        assertThat(ScoringService.combineAdditive(check("A1"), fourVotes("A1", 3)).deducted()).isEqualTo(1);
        assertThat(ScoringService.combineAdditive(check("A1"), fourVotes("A1", 4)).deducted()).isZero();
    }

    @Test
    void 네_표면_큰_감점은_세_표부터_깎고_두_표는_깎지_않는다() {
        CheckOutcome three = ScoringService.combineAdditive(check("S1"), fourVotes("S1", 3));
        assertThat(three.status()).isEqualTo("SPLIT");
        assertThat(three.deducted()).isEqualTo(4); // round(5 x 3/4)
        assertThat(ScoringService.combineAdditive(check("S1"), fourVotes("S1", 2)).deducted()).isZero();
        assertThat(ScoringService.combineAdditive(check("S1"), fourVotes("S1", 1)).deducted()).isZero();
    }

    @Test
    void 가산식은_claude를_설정한_횟수만큼_부른다() {
        Judge claude = org.mockito.Mockito.mock(Judge.class);
        Judge openai = org.mockito.Mockito.mock(Judge.class);
        org.mockito.Mockito.when(claude.name()).thenReturn("claude");
        org.mockito.Mockito.when(claude.calls()).thenReturn(1);
        org.mockito.Mockito.when(openai.name()).thenReturn("openai");
        org.mockito.Mockito.when(openai.calls()).thenReturn(2);
        assertThat(ScoringService.callsFor(claude, true, 2)).isEqualTo(2);
        assertThat(ScoringService.callsFor(openai, true, 2)).isEqualTo(2);
        assertThat(ScoringService.callsFor(claude, false, 2)).isEqualTo(1);
        // 가산식은 채점 1건에 4번 부르므로 동시 4건이면 16개
        assertThat(ScoringService.judgeThreads(4, List.of(claude, openai), 2)).isEqualTo(16);
    }

    private static CheckOutcome got(String code, int deducted) {
        Check c = check(code);
        return new CheckOutcome(code, c.label(), c.method().name(), c.points(), deducted, "X", List.of(), "r");
    }

    @Test
    void 항목_점수는_받은_점수에_g를_곱하고_큰_감점을_뺀다() {
        // 활용 20점 중 A1(4)과 A2(6)만 받음 → 10점, g 0.75 → 8점(7.5 올림), 큰 감점 S3(5) → 3점
        Map<String, CheckOutcome> results = new LinkedHashMap<>();
        results.put("A1", got("A1", 0));
        results.put("A2", got("A2", 0));
        results.put("A3", got("A3", 3));
        results.put("A4", got("A4", 4));
        results.put("A5", got("A5", 3));
        results.put("S3", got("S3", 5));
        ItemResult usage = ScoringService.additiveItem(RubricService.item("usage"), DEV, results, 0.75);
        assertThat(usage.score()).isEqualTo(3);
        CheckOutcome scale = usage.checks().stream().filter(c -> c.code().equals("Gu")).findFirst().orElseThrow();
        assertThat(scale.deducted()).isEqualTo(2); // 10 → 8
        // DB 가 계산하는 항목 점수(배점 - 체크별 못 받은 점수 합)와 같다
        int dbScore = Math.max(0, usage.max() - usage.checks().stream().mapToInt(CheckOutcome::deducted).sum());
        assertThat(dbScore).isEqualTo(usage.score());
    }

    @Test
    void 결과_항목에는_g를_곱하지_않고_제한_시간_감점만_뺀다() {
        Map<String, CheckOutcome> results = new LinkedHashMap<>();
        results.put("R", got("R", 15)); // 결과 15점
        results.put("S2", got("S2", 4));
        ItemResult delivery = ScoringService.additiveItem(RubricService.item("delivery"), DEV, results, 0.5);
        assertThat(delivery.score()).isEqualTo(11);
        assertThat(delivery.checks()).noneMatch(c -> AdditiveRubricService.isScale(c.code()));
    }

    @Test
    void AI를_안_쓴_응시는_과정_점수가_없다() {
        Map<String, CheckOutcome> results = new LinkedHashMap<>();
        for (Check c : DEV) {
            if (c.item().equals("control") && c.method() == RubricService.Method.JUDGE) {
                results.put(c.code(), AdditiveScoringTest.skipped(c));
            }
        }
        ItemResult control = ScoringService.additiveItem(RubricService.item("control"), DEV, results, 1.0);
        assertThat(control.score()).isZero();
    }

    private static CheckOutcome skipped(Check c) {
        boolean penalty = AdditiveRubricService.isPenalty(c.code());
        return new CheckOutcome(c.code(), c.label(), c.method().name(), c.points(), penalty ? 0 : c.points(), "SKIPPED", List.of(), "AI 없음");
    }

    private static ChatTurnStateDto turn(int n, String role, String text, ChatTurnStateDto.AssistantRequest request) {
        return new ChatTurnStateDto(n, role, Instant.parse("2026-12-03T04:00:00Z").plusSeconds(n * 10L), text, null, null, request, null, null, null);
    }

    @Test
    void 대화_기록에_첨부_파일_이름이_들어간다() {
        String sent = "이 표로 합계를 구해 줘\n<attachment name=\"자료/거래표.csv\">\n표...\n</attachment>\n"
                + "<attachment name=\"자료/보고서.pdf\" pages=\"1-2\">\n글...\n</attachment>";
        var request = new ChatTurnStateDto.AssistantRequest("m", 1000, null, "sys", List.of(
                new ChatTurnStateDto.Message("user", "이전 질문\n<attachment name=\"자료/옛날.csv\">\n...\n</attachment>"),
                new ChatTurnStateDto.Message("assistant", "답"),
                new ChatTurnStateDto.Message("user", sent)));
        List<ChatTurnStateDto> turns = List.of(
                turn(1, "user", "이 표로 합계를 구해 줘", null),
                turn(2, "ai", "합계는 100입니다", request),
                turn(3, "user", "고마워", null),
                turn(4, "ai", "네", new ChatTurnStateDto.AssistantRequest("m", 1000, null, "sys",
                        List.of(new ChatTurnStateDto.Message("user", "고마워")))));
        String text = ScoringService.transcript(turns, Instant.parse("2026-12-03T04:00:00Z"));
        assertThat(text).contains("첨부: 자료/거래표.csv, 자료/보고서.pdf(1-2쪽)");
        assertThat(text).doesNotContain("옛날.csv");
        assertThat(text.split("첨부:", -1)).hasSize(2); // 첨부가 없는 질문에는 줄을 넣지 않는다
        assertThat(text).contains("#T01 응시자").contains("#T02 AI");
    }

    @Test
    void 요청_원문이_없는_AI_턴은_첨부가_없다() {
        assertThat(ScoringService.attachmentNames(turn(2, "ai", "답", null))).isEmpty();
        assertThat(ScoringService.attachmentNames(turn(1, "user", "질문", null))).isEmpty();
    }

    @Test
    void 따옴표가_든_파일_이름을_되돌린다() {
        var request = new ChatTurnStateDto.AssistantRequest("m", 1, null, "s", List.of(
                new ChatTurnStateDto.Message("user", "q <attachment name=\"자료/a&quot;b.csv\">x</attachment>")));
        assertThat(ScoringService.attachmentNames(turn(2, "ai", "답", request))).containsExactly("자료/a\"b.csv");
    }
}
