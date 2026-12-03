package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 2026-12-03 비개발 3차 검토 고치기: 절차 문장, 확정값, 대안 해석, 문항 간 노출, 숫자 밀도, 날짜 흩기, 근거 쪽 */
class BizExposureTest {

    private static final ObjectMapper JSON = new ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final String DOC_A = "자료/검토 안내.pdf";
    private static final String DOC_B = "자료/운영 메모.pdf";

    private static BlueprintDto example() throws Exception {
        return BlueprintService.normalized(JSON.readValue(TaskPromptService.BIZ_EXAMPLE, BizBlueprintDto.class).toBlueprint(), true);
    }

    private static BlueprintDto withFacts(BlueprintDto b, List<BlueprintDto.Fact> facts) {
        return new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), facts, b.examples(), b.flaws(),
                b.judgments(), b.trapKeywords(), b.conclusion(), b.tables(), b.figures(), b.docs(), b.questionPlan(), b.cases(), b.neededFiles(), b.fillers());
    }

    private static BlueprintDto withFlaws(BlueprintDto b, List<BlueprintDto.Flaw> flaws) {
        return new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), flaws,
                b.judgments(), b.trapKeywords(), b.conclusion(), b.tables(), b.figures(), b.docs(), b.questionPlan(), b.cases(), b.neededFiles(), b.fillers());
    }

    private static BlueprintDto withTablesAndCases(BlueprintDto b, List<BlueprintDto.Table> tables, List<BlueprintDto.Case> cases) {
        return new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), b.flaws(),
                b.judgments(), b.trapKeywords(), b.conclusion(), tables, b.figures(), b.docs(), b.questionPlan(), cases, b.neededFiles(), b.fillers());
    }

    @Test
    @DisplayName("프롬프트의 BIZ 예는 새 노출 검사에도 걸리지 않는다")
    void exampleIsClean() throws Exception {
        BlueprintDto b = example();
        assertThat(BizExposureService.proceduralProblems(b)).isEmpty();
        assertThat(BizExposureService.confirmedValueProblems(b)).isEmpty();
        assertThat(BizExposureService.alternativeProblems(b)).isEmpty();
        assertThat(BizExposureService.askProblems(b)).isEmpty();
        assertThat(BizExposureService.frameCheck(b).ok()).isTrue();
    }

    @Test
    @DisplayName("계산 절차를 직접 말하는 근거 문장은 걸린다(partner-monthly-settlement)")
    void proceduralSentences() throws Exception {
        BlueprintDto b = example();
        for (String s : List.of("전 분기 정산 실적 칸은 판매수수료 차감 후 지급대장의 확정액으로 적혀 있다.", "전 분기 판매 실적 칸의 원천은 취소·재주문·반품 조정을 마친 주문 마감장이다.",
                "8월 월별 매출 보고의 집계 축은 결제 정산 화면의 정산월 항목이다.", "월별 매출은 정산월 기준으로 집계한다.")) {
            var facts = new ArrayList<>(b.facts());
            facts.add(new BlueprintDto.Fact(s, DOC_B));
            assertThat(BizExposureService.proceduralProblems(withFacts(b, facts))).as(s).hasSize(1);
        }
    }

    @Test
    @DisplayName("문항과 같은 기간·대상의 확정 결과값은 걸리고, 지난 기간 기록은 안 걸린다(subscription-monthly-revenue)")
    void confirmedValue() throws Exception {
        BlueprintDto b = example();
        var same = new ArrayList<>(b.facts());
        same.add(new BlueprintDto.Fact("새봄 캠페인 6월 전환 실적 확정값은 400건이다.", DOC_B));
        assertThat(BizExposureService.confirmedValueProblems(withFacts(b, same))).anyMatch(p -> p.contains("Q2") && p.contains("확정 결과값"));
        var past = new ArrayList<>(b.facts());
        past.add(new BlueprintDto.Fact("지난 분기 새봄 캠페인 전환 실적 확정값은 750건이다.", DOC_B));
        assertThat(BizExposureService.confirmedValueProblems(withFacts(b, past))).isEmpty();
    }

    @Test
    @DisplayName("과거 기록 값이 정답 해석과 대안 해석에서 같으면 걸린다(store-price-label-review 8월 82 대 82)")
    void alternativeInterpretation() throws Exception {
        BlueprintDto b = example();
        var f = b.flaws().getFirst();
        var facts = new ArrayList<>(b.facts());
        facts.add(new BlueprintDto.Fact("8월 전점 시정 준비비 표시액 82천 원.", DOC_B));
        BlueprintDto base = withFacts(b, facts);
        var missing = new BlueprintDto.Flaw("B11 단수 처리", f.where(), f.evidence(), f.caughtBy(), f.wrongAnswer(), null, null, null, null);
        assertThat(BizExposureService.alternativeProblems(withFlaws(base, List.of(missing)))).singleElement().satisfies(p -> assertThat(p).contains("altRule"));
        var same = new BlueprintDto.Flaw("B11 단수 처리", f.where(), f.evidence(), f.caughtBy(), f.wrongAnswer(), null, "점포별 올림", "82천 원", "82천 원");
        assertThat(BizExposureService.alternativeProblems(withFlaws(base, List.of(same)))).singleElement().satisfies(p -> assertThat(p).contains("같은 결과"));
        var split = new BlueprintDto.Flaw("B11 단수 처리", f.where(), f.evidence(), f.caughtBy(), f.wrongAnswer(), null, "점포별 올림", "82천 원", "83천 원");
        assertThat(BizExposureService.alternativeProblems(withFlaws(base, List.of(split)))).isEmpty();
        var unseen = new BlueprintDto.Flaw("B11 단수 처리", f.where(), f.evidence(), f.caughtBy(), f.wrongAnswer(), null, "점포별 올림", "91천 원", "92천 원");
        assertThat(BizExposureService.alternativeProblems(withFlaws(base, List.of(unseen)))).singleElement().satisfies(p -> assertThat(p).contains("어디에도 없습니다"));
        var other = new BlueprintDto.Flaw("B9 실적 정의", f.where(), f.evidence(), f.caughtBy());
        assertThat(BizExposureService.alternativeProblems(withFlaws(base, List.of(other)))).isEmpty(); // 대안 해석은 B7·B8·B11 에만
    }

    @Test
    @DisplayName("함정 근거 문장이 같은 명사형 한 줄 틀을 되풀이하면 경고")
    void sameFrame() throws Exception {
        BlueprintDto b = example();
        var f = b.flaws().getFirst();
        var flaw = new BlueprintDto.Flaw(f.what(), f.where(), "전 분기 필수교육 보고서의 회사 이수율 확정값 75%.", f.caughtBy(), f.wrongAnswer(), null);
        var cases = new ArrayList<>(b.cases());
        var q = cases.get(2);
        cases.set(2, new BlueprintDto.Case(q.name(), q.situation(), q.expected(), "8월 마감 정산표의 전체 협력사 불량률 기재값 12.8%.", q.ask(), q.choices(), false));
        BlueprintDto two = withTablesAndCases(withFlaws(b, List.of(flaw)), b.tables(), cases);
        var check = BizExposureService.frameCheck(two);
        assertThat(check.ok()).isFalse();
        assertThat(check.needsRegeneration()).isFalse(); // 경고
        assertThat(check.stages()).containsExactly("BLUEPRINT");
        var varied = new BlueprintDto.Flaw(f.what(), f.where(), "전 분기 이수율은 담당 과장이 시스템 값으로 75%라고 회의에서 말함.", f.caughtBy(), f.wrongAnswer(), null);
        assertThat(BizExposureService.frameCheck(withTablesAndCases(withFlaws(b, List.of(varied)), b.tables(), cases)).ok()).isTrue();
    }

    private static BlueprintDto supportTask() throws Exception {
        BlueprintDto b = example();
        var table = new BlueprintDto.Table("자료/지원 신청.csv", List.of("신청자", "기본 지원금"), List.of(List.of("가람", "100000"), List.of("누리", "120000"), List.of("다온", "130000"), List.of("라온", "140000")));
        var cases = List.of(new BlueprintDto.Case("Q3", "세 신청자 기본 지원금 합계", "390000", "기본 지원금은 한도 200000원 이하로 정한다.", "누리, 다온, 라온의 기본 지원금 소요액 합계", List.of(), false),
                new BlueprintDto.Case("Q5", "가람과 누리의 자격", "가람 부적격", "자격 기준은 심사표 10점 이상이다.", "가람과 누리의 기본 지원 자격", List.of(), false));
        return withTablesAndCases(b, List.of(table), cases);
    }

    @Test
    @DisplayName("한 문항이 가람을 빼고 묻고 다른 문항 정답이 가람 부적격이면 걸린다(community-volunteer-support Q3 대 Q5)")
    void questionLeaksExcludedItem() throws Exception {
        BlueprintDto b = supportTask();
        assertThat(BizExposureService.askProblems(b)).singleElement().satisfies(p -> assertThat(p).contains("Q3").contains("가람").contains("Q5"));
        var leaking = new BizQuestionsDto(List.of(new BizQuestionsDto.Question("Q3", "누리, 다온, 라온의 기본 지원금 소요액 합계는 몇 원입니까?", List.of())));
        var check = BizExposureService.questionCheck(b, leaking);
        assertThat(check.ok()).isFalse();
        assertThat(check.stages()).containsExactly("QUESTIONS");
        var whole = new BizQuestionsDto(List.of(new BizQuestionsDto.Question("Q3", "신청자 네 명 가운데 자격을 갖춘 신청자의 기본 지원금 소요액 합계는 몇 원입니까?", List.of())));
        assertThat(BizExposureService.questionCheck(b, whole).ok()).isTrue();
        var allNamed = new BizQuestionsDto(List.of(new BizQuestionsDto.Question("Q3", "가람, 누리, 다온, 라온 중 자격을 갖춘 신청자의 소요액 합계는 몇 원입니까?", List.of())));
        assertThat(BizExposureService.questionCheck(b, allNamed).ok()).isTrue();
    }

    private static BizDraftDto.DocDraft doc(String path, String body) {
        return new BizDraftDto.DocDraft(path, List.of(body));
    }

    @Test
    @DisplayName("필요한 문서의 숫자 밀도가 관련 적은 문서 평균의 0.6배 아래면 그 문서만 걸린다")
    void density() throws Exception {
        BlueprintDto b = example();
        String sparse = "가".repeat(950) + "2026-03-12";
        String dense = ("정산표 2026-03-12 14건 확인 ").repeat(40);
        var needed = List.of(doc(DOC_A, sparse), doc(DOC_B, dense));
        var fillers = List.of(doc("자료/지난 분기 캠페인 결산.pdf", dense), doc("자료/고객센터 주간 회의록.pdf", dense));
        var a = BizDensityService.assess(b, needed, fillers);
        assertThat(a.lowNeeded()).containsExactly(DOC_A);
        assertThat(BizDensityService.check(b, needed, fillers).needsRegeneration()).isTrue(); // M6 실패, 작성에서 그 문서만
        assertThat(BizDensityService.check(b, needed, fillers).stages()).containsExactly("WRITING");
        var fixed = List.of(doc(DOC_A, dense), doc(DOC_B, dense));
        assertThat(BizDensityService.assess(b, fixed, fillers).ok()).isTrue();
        // 관련 적은 문서가 필요한 문서보다 지나치게 촘촘하면 관련 적은 쪽이 걸린다
        String packed = "1234567890 ".repeat(90);
        String mid = ("가".repeat(90) + " 20260312 ").repeat(10);
        var tooDense = List.of(doc("자료/지난 분기 캠페인 결산.pdf", packed), doc("자료/고객센터 주간 회의록.pdf", mid));
        var midNeeded = List.of(doc(DOC_A, mid), doc(DOC_B, mid));
        assertThat(BizDensityService.assess(b, midNeeded, tooDense).highFillers()).containsExactly("자료/지난 분기 캠페인 결산.pdf");
    }

    @Test
    @DisplayName("작성일은 시나리오 기간 안에서 문서마다 흩어지고 필요한 문서끼리만 모이지 않는다")
    void datesSpread() throws Exception {
        BlueprintDto b = example();
        var fillers = new ArrayList<BlueprintDto.Filler>();
        for (String n : List.of("자료/지난 분기 캠페인 결산.pdf", "자료/고객센터 주간 회의록.pdf", "자료/광고 운영 보고서.pdf", "자료/외주 정산 내역.pdf", "자료/지난달 안내 공문.pdf")) {
            fillers.add(new BlueprintDto.Filler(n, "일반 업무", false));
        }
        BlueprintDto bp = b.withMaterials(b.neededFiles(), fillers);
        Map<String, String> dates = DocDateService.schedule(bp);
        assertThat(dates).hasSize(2 + 5);
        assertThat(dates.values().stream().distinct().count()).isGreaterThanOrEqualTo(5);
        assertThat(dates.values()).allSatisfy(d -> assertThat(d).startsWith("2026-"));
        assertThat(DocDateService.separable(dates, b.neededFiles())).isFalse();
        assertThat(DocDateService.schedule(bp)).isEqualTo(dates); // 같은 설계도면 같은 날짜
        // 머리의 작성일은 모델이 쓴 날짜가 아니라 코드가 정한 날짜
        var cast = DocKindService.cast(bp);
        List<String> pages = List.of("문서 종류: 보고서\n작성일: 2026-12-03\n작성자: 김서연\n\n## 1. 개요\n내용");
        var meta = PdfMarkdownService.parse(DocKindService.withHead("보고서", DOC_A, pages, cast)).meta();
        assertThat(meta.get("작성일")).isEqualTo(dates.get(DOC_A));
        var memo = List.of("문서 종류: 회의록\n작성일: 2026-12-03\n일시: 2026-12-03 14:00\n작성자: 김서연\n\n## 1. 개요\n내용");
        var minutes = PdfMarkdownService.parse(DocKindService.withHead("회의록", "자료/고객센터 주간 회의록.pdf", memo, cast)).meta();
        assertThat(minutes.get("일시")).startsWith(dates.get("자료/고객센터 주간 회의록.pdf"));
    }

    @Test
    @DisplayName("문항 근거 쪽은 계산에 쓰인 문서 값(상한 등)이 있는 문서도 포함한다(reusable-package-points Q1)")
    void sourcesIncludeCalcDocuments() throws Exception {
        BlueprintDto b = example();
        var facts = new ArrayList<>(b.facts());
        facts.add(new BlueprintDto.Fact("지난달 정산 보고서의 상점 포인트는 240포인트로 적혀 있다.", DOC_B));
        BlueprintDto bp = withFacts(b, facts);
        String basis = "배정 후보 심사표는 전환 실적 450건 이상인 캠페인만 통과로 표시한다.";
        var c = new BlueprintDto.Case("Q1", "지난달 240포인트에 새 가중치를 적용한 잔여", "30", basis, "잔여 포인트", List.of(), false);
        var withCalc = BizQuestionService.sourcesOf(bp, c, null, "240-v(\"자료/캠페인 실적.csv\", \"캠페인=새봄\", \"전환 건수\")");
        assertThat(withCalc).extracting(BizDraftDto.Source::path).contains(DOC_A, DOC_B);
        var plain = new BlueprintDto.Case("Q1", "잔여 포인트", "30", basis, "잔여 포인트", List.of(), false);
        assertThat(BizQuestionService.sourcesOf(bp, plain, null, null)).extracting(BizDraftDto.Source::path).doesNotContain(DOC_B);
    }

    @Test
    @DisplayName("함정을 놓치게 하는 오답 보기의 근거 문서도 근거 쪽에 든다")
    void sourcesIncludeTrapEvidenceOfWrongChoice() throws Exception {
        BlueprintDto b = example();
        var f = b.flaws().getFirst();
        var flaw = new BlueprintDto.Flaw(f.what(), f.where(), f.evidence(), "Q2", "두 캠페인 모두 배정 후보로 정한다.", null);
        var q1 = b.cases().getFirst();
        BlueprintDto bp = withFlaws(b, List.of(flaw));
        var sources = BizQuestionService.sourcesOf(bp, q1, null, null);
        assertThat(sources).extracting(BizDraftDto.Source::path).contains(DOC_B); // 함정 근거("취소 처리된 건을 뺀 …")는 운영 메모에 있다
    }
}
