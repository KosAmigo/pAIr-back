package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 5차 검토(2026-12-04) 반영: 5차 과제 사례를 고정 입력으로 */
class BizReview5Test {

    private static BizDraftDto.DocDraft doc(String path, String body) {
        return new BizDraftDto.DocDraft(path, List.of(body));
    }

    private static BlueprintDto blueprint(List<BizBlueprintDto.Flaw> flaws, List<BizBlueprintDto.Case> cases, List<BlueprintDto.Table> tables, List<BlueprintDto.Fact> facts, List<String> needed) {
        return new BizBlueprintDto("t", "s", "c", "k", List.of(), "상황", facts, flaws, List.of(), List.of(), null, tables, List.of(), List.of(), List.of(), cases, needed, List.of()).toBlueprint();
    }

    @Test
    @DisplayName("delivery: AI 답 97.0 과 정답 96.9 는 같은 값이 아니다(소수 한 자리 0.05 미만만 같음). 정수 답과 큰 수는 반올림 차이만 허용")
    void soloCompareUsesAnswerDigits() {
        assertThat(BizSoloSolveService.sameAtDigits(97.0, "96.9")).isFalse();
        assertThat(BizSoloSolveService.sameAtDigits(96.9, "96.9")).isTrue();
        assertThat(BizSoloSolveService.sameAtDigits(96.94, "96.9")).isTrue();
        assertThat(BizSoloSolveService.sameAtDigits(420000.0, "420000")).isTrue();
        assertThat(BizSoloSolveService.sameAtDigits(420001.0, "420000")).isFalse();
        assertThat(BizSoloSolveService.sameAtDigits(null, "10")).isFalse();
        assertThat(BizSoloSolveService.sameAtDigits(10.0, "10원")).isTrue();
        // 정답 키 검산의 0.5% 오차는 그대로(96.9 와 97.0 이 같다고 나옴)
        assertThat(BizCheckService.close(97.0, 96.9)).isTrue();
    }

    @Test
    @DisplayName("branch/channel: B2 함정 문항 문장에 보고 기준 낱말이 없고 기본 해석 값이 정답과 다르면 경고, 월보를 가리키면 통과")
    void reportBasisSentence() {
        var flaw = new BizBlueprintDto.Flaw("전사 이수율은 지점 단순평균", "자료/월보.pdf", "전월 월보 전사 이수율 75%", "Q2", "60", null, null, null);
        var q2 = new BizBlueprintDto.Case("Q2", "당월 전사 이수율", "70", "근거", "전사 이수율", List.of());
        BlueprintDto bp = blueprint(List.of(flaw), List.of(q2), List.of(), List.of(), List.of());
        var bad = new BizQuestionsDto(List.of(new BizQuestionsDto.Question("Q2", "당월 전사 이수율은 몇 퍼센트인가?", List.of())));
        var good = new BizQuestionsDto(List.of(new BizQuestionsDto.Question("Q2", "당월 월보에 기재할 전사 이수율은 몇 퍼센트인가?", List.of())));
        var warn = BizFairnessService.reportBasis(bp, "[B2 합산 기준] 단순평균", bad);
        assertThat(warn.ok()).isFalse();
        assertThat(warn.level()).isEqualTo(com.pair.domain.taskgen.dto.GenCheckResultDto.WARN);
        assertThat(BizFairnessService.reportBasis(bp, "[B2 합산 기준] 단순평균", good).ok()).isTrue();
        // 보고 산식이 아닌 유형(B8)은 보지 않는다
        assertThat(BizFairnessService.reportBasis(bp, "[B8 적용 순서] 한도 먼저", bad).ok()).isTrue();
    }

    @Test
    @DisplayName("regional/subscription: B8 '인정 한도' 용어와 B9 제외 항목 열 이름은 경고")
    void termsAndColumns() {
        var facts = List.of(new BlueprintDto.Fact("건별 인정 한도는 200,000원이다", "자료/규정.pdf"));
        var casePlain = new BizBlueprintDto.Case("Q2", "합계", "330000", "근거", "제작 지원금 합계", List.of());
        BlueprintDto b8 = blueprint(List.of(), List.of(casePlain), List.of(), facts, List.of());
        assertThat(BizFairnessService.terms(b8, "[B8 적용 순서] 한도 먼저").ok()).isFalse();
        var open = blueprint(List.of(), List.of(casePlain), List.of(), List.of(new BlueprintDto.Fact("건별 지급 한도는 200,000원이다", "자료/규정.pdf")), List.of());
        assertThat(BizFairnessService.terms(open, "[B8 적용 순서] 한도 먼저").ok()).isTrue();

        var sales = new BlueprintDto.Table("자료/결제.csv", List.of("주문액", "환불액", "체험 신청"), List.of(List.of("1", "2", "3")));
        var ask = new BizBlueprintDto.Case("Q1", "매출", "-200000", "근거", "이번 분기 매출 실적", List.of());
        BlueprintDto b9 = blueprint(List.of(), List.of(ask), List.of(sales), List.of(), List.of());
        assertThat(BizFairnessService.terms(b9, "[B9 실적 정의] 환불 제외").ok()).isFalse();
        assertThat(BizFairnessService.terms(b9, "[B2 합산 기준] 단순평균").ok()).isTrue();
    }

    @Test
    @DisplayName("subscription: 재시도 뒤 지난 분기 값 8,120,000 이 문서에서 사라지면 경고, 문서에 있으면 통과")
    void pastValueKept() {
        var flaw = new BizBlueprintDto.Flaw("매출 실적은 입금액", "자료/결제 대조서.pdf", "근거", "Q1", "9500000", null, "지난 분기 매출 실적 합계 8120000원", null);
        BlueprintDto bp = blueprint(List.of(flaw), List.of(), List.of(), List.of(), List.of("자료/결제 대조서.pdf"));
        var lost = List.of(doc("자료/결제 대조서.pdf", "작성일: 2026-07-20\n\n매출 실적 칸에 연결된 자료는 결제 원장의 입금액 열이다."));
        var kept = List.of(doc("자료/결제 대조서.pdf", "작성일: 2026-07-20\n\n지난 분기 매출 실적 합계는 8,120,000원으로 보고됨. 입금액 열과 연결함."));
        assertThat(BizFairnessService.pastValues(bp, lost).ok()).isFalse();
        assertThat(BizFairnessService.pastValues(bp, kept).ok()).isTrue();
    }

    @Test
    @DisplayName("facility/branch: 본문에 생성기 지시문 말투('다시 나열하기보다', '다시 적는 방식 대신')가 있으면 경고. 보통 문장은 통과")
    void generatorInstructionLeak() {
        var leaked = List.of(doc("자료/월보.pdf", "이번 보고에는 지점별 실적을 다시 나열하기보다 전사 수치를 중심으로 적음.\n이번 전달 내용은 시설별 수치를 다시 적는 방식 대신 합계만 보냄."));
        assertThat(BizFairnessService.leakHits(leaked)).hasSize(2);
        assertThat(BizFairnessService.leak(leaked).ok()).isFalse();
        var clean = List.of(doc("자료/월보.pdf", "9월 12일 지점별 이수 현황을 취합해 교육팀에 보냄.\n전사 이수율은 75퍼센트로 보고함."));
        assertThat(BizFairnessService.leak(clean).ok()).isTrue();
    }

    @Test
    @DisplayName("subscription: 작성일 2026-07-20 인데 후속 기한이 2026-06-27 이면 경고")
    void deadlineBeforeWritten() {
        var bad = List.of(doc("자료/회의록.pdf", "문서 종류: 회의록\n작성일: 2026-07-20\n\n## 후속 조치\n- 대사 결과 확인 기한 2026-06-27"));
        assertThat(BizFairnessService.deadlineHits(bad)).hasSize(1);
        var ok = List.of(doc("자료/회의록.pdf", "문서 종류: 회의록\n작성일: 2026-07-20\n\n## 후속 조치\n- 대사 결과 확인 기한 2026-07-27"));
        assertThat(BizFairnessService.deadlineHits(ok)).isEmpty();
    }

    @Test
    @DisplayName("facility: 작성일 09-28 보고서가 '9월 30일 반영'을 서술하면 본문 가장 늦은 날짜가 09-30 이 되어 작성일이 올라간다")
    void monthDayBodyDate() {
        List<String> pages = List.of("문서 종류: 보고서\n작성일: 2026-09-28\n\n## 1. 개요\n9월 30일 반영 예정분을 포함해 접수 건수를 정리함.");
        assertThat(DocKindService.latestBodyDate(pages)).isEqualTo("2026-09-30");
    }

    @Test
    @DisplayName("함정 근거 문장 안내: 함정마다 따로 보고 지난 값은 지우지 않게 한다")
    void trapDodgedKeepsPastValue() {
        BizDraftDto d = BizFixtures.good("r5");
        // 모든 단답형을 맞혔다(함정이 통하지 않음): 근거 문장 수정 요청에 지난 값을 지우지 말라는 안내가 있다
        var check = BizSoloSolveService.trapDodged(d, List.of("1", "2", "21080", "2000"));
        assertThat(check).isNotNull();
        assertThat(check.detail()).contains("지난 기간의 값은 지우지 말고").contains("AI 답");
    }
}
