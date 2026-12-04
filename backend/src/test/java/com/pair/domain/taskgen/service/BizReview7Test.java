package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BizSentenceFixDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 7차 검토(2026-12-04) 반영: 함정 문항 문장 고침, 이름 낱말 검사, 날짜 보정 */
class BizReview7Test {

    private static final String TRAP = "[B9 실적 정의] 입금액 기준";

    private static BlueprintDto farm(List<BlueprintDto.Filler> fillers, List<String> needed) {
        var flaw = new BizBlueprintDto.Flaw("판매실적은 입금액", "자료/공동 성과표.pdf", "지난 분기 판매실적 합계는 입금액 합과 같다", "Q2", "100000", null, null, null);
        var q1 = new BizBlueprintDto.Case("Q1", "권역 수", "1", "근거", "이번 분기 권역별 판매실적이 기준을 충족하는 권역 수", List.of("1", "2", "3"));
        var q2 = new BizBlueprintDto.Case("Q2", "부족액", "880000", "근거", "이번 분기 전체 판매실적의 목표 대비 부족액", List.of());
        var q5 = new BizBlueprintDto.Case("Q5", "상자", "18000", "근거", "배송상자 예산 부족액", List.of());
        BlueprintDto b = new BizBlueprintDto("t", "s", "c", "k", List.of(), "상황", List.of(), List.of(flaw), List.of(), List.of(), null, List.of(), List.of(), List.of(),
                List.of(), List.of(q1, q2, q5), needed, fillers).toBlueprint();
        return b;
    }

    private static BizQuestionsDto questions(String q1, String q2, String q5) {
        return new BizQuestionsDto(List.of(new BizQuestionsDto.Question("Q1", q1, List.of()), new BizQuestionsDto.Question("Q2", q2, List.of()),
                new BizQuestionsDto.Question("Q5", q5, List.of())));
    }

    @Test
    @DisplayName("295: caughtBy(Q2)만이 아니라 같은 정의를 타는 Q1도 보고 기준을 가리켜야 한다. 상관없는 Q5는 보지 않는다")
    void reportBasisCoversAllTrapQuestions() {
        BlueprintDto bp = farm(List.of(), List.of());
        var bad = questions("이번 분기 판매실적이 기준을 충족하는 권역은 몇 개입니까?", "공동 성과표에 기재되는 전체 판매실적은 목표보다 몇 원 부족합니까?", "배송상자 예산은 몇 원 부족합니까?");
        assertThat(BizFairnessService.trapQuestionIds(bp)).containsExactly("Q1", "Q2");
        assertThat(BizFairnessService.reportBasisMissing(bp, TRAP, bad)).containsExactly("Q1");
        assertThat(BizFairnessService.reportBasis(bp, TRAP, bad).ok()).isFalse();
        var good = questions("공동 성과표에 기재되는 판매실적이 기준을 충족하는 권역은 몇 개입니까?", "공동 성과표에 기재되는 전체 판매실적은 목표보다 몇 원 부족합니까?", "배송상자 예산은 몇 원 부족합니까?");
        assertThat(BizFairnessService.reportBasisMissing(bp, TRAP, good)).isEmpty();
        assertThat(BizFairnessService.reportBasisMissing(bp, "[B8 적용 순서] 한도 먼저", bad)).isEmpty();
    }

    @Test
    @DisplayName("문장 고침은 숫자가 같고 자료 이름을 새로 넣지 않고 보고 기준을 가리킬 때만 받는다")
    void applyKeepsOnlySafeRewrites() {
        BlueprintDto bp = farm(List.of(), List.of());
        String old1 = "이번 분기 판매실적이 기준을 충족하는 권역은 몇 개입니까?";
        var q = questions(old1, "공동 성과표에 기재되는 전체 판매실적은 목표보다 몇 원 부족합니까?", "배송상자 예산은 몇 원 부족합니까?");
        Map<String, String> targets = BizQuestionFixService.targets(bp, TRAP, q);
        assertThat(targets).containsOnlyKeys("Q1");
        List<String> titles = List.of("공동 성과표 보고서");
        String fixed = "분기 보고에 기재되는 이번 분기 판매실적이 기준을 충족하는 권역은 몇 개입니까?";
        var ok = BizQuestionFixService.apply(q, new BizSentenceFixDto(List.of(new BizSentenceFixDto.Fix(old1, fixed))), targets, titles);
        assertThat(ok.questions().getFirst().content()).isEqualTo(fixed);
        assertThat(ok.questions().get(1)).isEqualTo(q.questions().get(1));
        assertThat(BizFairnessService.reportBasisMissing(bp, TRAP, ok)).isEmpty();
        // 숫자가 바뀜, 자료 이름을 넣음, 보고 기준을 안 가리킴: 원문 그대로
        for (String bad : List.of("분기 보고에 기재되는 판매실적이 기준을 충족하는 권역은 3개입니까?", "공동 성과표 보고서의 판매실적이 기준을 충족하는 권역은 몇 개입니까?", "이번 분기 판매실적을 충족하는 권역은 몇 개입니까?")) {
            var same = BizQuestionFixService.apply(q, new BizSentenceFixDto(List.of(new BizSentenceFixDto.Fix(old1, bad))), targets, titles);
            assertThat(same.questions().getFirst().content()).isEqualTo(old1);
        }
    }

    @Test
    @DisplayName("문서가 쓰는 기준 말 후보는 자료 이름과 같은 말을 뺀다")
    void standardWordsSkipTitles() {
        String text = "공동 성과표에 따라 집계함. 공동 성과표 확인. 협약 보고서를 첨부함. 월보에 기재함";
        assertThat(BizQuestionFixService.standardWords(text, List.of("협약 보고서"))).contains("성과표", "월보").doesNotContain("협약 보고서");
    }

    @Test
    @DisplayName("293, 299: 문항이 쓰는 시기 낱말(구월=9월)이 필요한 자료 이름에만 있으면 경고, 필러 이름에도 있으면 통과")
    void nameWordsOnlyInNeededNames() {
        var plain = new BlueprintDto.Filler("자료/방문예약 수치표.csv", "방문 예약 표");
        var nine = new BlueprintDto.Filler("자료/구월 청구 방문예약 수치표.csv", "방문 예약 표");
        List<String> needed = List.of("자료/구월 청구 수치표.csv");
        var q = questions("9월 청구액은 몇 원입니까?", "공동 성과표에 기재되는 판매실적은?", "배송상자는?");
        GenCheckResultDto warn = BizFairnessService.nameWords(farm(List.of(plain), needed), "설명", q);
        assertThat(warn.ok()).isFalse();
        assertThat(warn.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(BizFairnessService.nameWords(farm(List.of(plain, nine), needed), "설명", q).ok()).isTrue();
        // 문항과 설명에 없는 낱말은 보지 않는다
        assertThat(BizFairnessService.nameWords(farm(List.of(plain), needed), "설명", questions("금액은?", "성과표?", "상자?")).ok()).isTrue();
    }

    @Test
    @DisplayName("보낸 날짜: 본문에 연도 없는 09-28 꼴 사건이나 9월 대상월만 적혀도 그 뒤 날짜로 올린다(모델이 쓴 날짜도)")
    void sentDateNotBeforeBody() {
        List<String> pages = List.of("보낸 사람: 계약실 김 대리\n보낸 날짜: 2026-08-10\n\n## 1. 경과\n09-28 점검 완료, 09-30 청구서를 접수했습니다.");
        assertThat(DocKindService.latestBodyDate(pages)).isEqualTo("2026-09-30");
        List<String> monthOnly = List.of("작성일: 2026-08-14\n\n## 1. 내용\n9월 심사표와 9월 출석을 확인했습니다.");
        assertThat(DocKindService.latestBodyDate(monthOnly)).isEqualTo("2026-09-30");
        List<String> plan = List.of("작성일: 2026-08-14\n\n## 1. 내용\n9월 점검은 예정이며 10월 말까지 제출합니다.");
        assertThat(DocKindService.latestBodyDate(plan)).isNull();
        var cast = CompanyRosterService.Cast.of("한빛상사");
        var meta = PdfMarkdownService.parse(DocKindService.withHead("메일", "자료/계약실 유지보수 메일.pdf", pages, cast)).meta();
        assertThat(meta.get("보낸 날짜").compareTo("2026-09-30")).isGreaterThanOrEqualTo(0);
    }
}
