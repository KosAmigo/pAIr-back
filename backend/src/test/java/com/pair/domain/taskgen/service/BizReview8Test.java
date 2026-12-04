package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizQuestionsDto;
import com.pair.domain.taskgen.dto.BizSentenceFixDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import com.pair.global.config.TaskGenProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 8차 검토(2026-12-05) 반영: 검수 교착, 자동 재작성 대상 축소, 날짜 보정 */
class BizReview8Test {

    private static final String TRAP = "[B2 합산 기준] 단순 평균";

    private static BlueprintDto bp(String caughtBy, String pastResult, String altPast) {
        var flaw = new BizBlueprintDto.Flaw("교육실 인원은 출장월 기준", "자료/증빙 대조서.pdf", "근거", caughtBy, "561000", "지급월 기준", pastResult, altPast);
        var q3 = new BizBlueprintDto.Case("Q3", "외부 교육실", "바다심화", "근거", "9월 출장 중 참석 인원 때문에 외부 교육실이 필요한 건명", List.of("바다심화", "다온실습"));
        var q4 = new BizBlueprintDto.Case("Q4", "교재", "527000", "근거", "9월 출장 참석자를 위한 교재 제작비", List.of());
        return new BizBlueprintDto("t", "s", "c", "k", List.of(), "상황", List.of(), List.of(flaw), List.of(), List.of(), null, List.of(), List.of(), List.of(),
                List.of(), List.of(q3, q4), List.of("자료/증빙 대조서.pdf"), List.of()).toBlueprint();
    }

    private static BizQuestionsDto questions(String q3, String q4) {
        return new BizQuestionsDto(List.of(new BizQuestionsDto.Question("Q3", q3, List.of("바다심화", "다온실습")), new BizQuestionsDto.Question("Q4", q4, List.of())));
    }

    @Test
    @DisplayName("308: 이미 9월 출장으로 기준이 닫힌 문항에는 보고 기준 말을 끼우지 않는다")
    void closedBasisQuestionIsNotRewritten() {
        BlueprintDto bp = bp("Q3, Q4", "400000", "480000");
        var q = questions("9월 출장 중 참석 인원 때문에 외부 교육실이 필요한 건명은 무엇입니까?", "9월 출장 참석자를 위한 교재 제작비는 몇 원입니까?");
        assertThat(BizFairnessService.reportBasisMissingCaught(bp, TRAP, q)).containsExactly("Q3", "Q4");
        assertThat(BizQuestionFixService.targets(bp, TRAP, q)).isEmpty();
    }

    @Test
    @DisplayName("함정에 걸리지 않은 문항은 대상이 아니다. 걸린 문항만 대상")
    void onlyCaughtQuestionsAreTargets() {
        var q = questions("외부 교육실이 필요한 건명은 무엇입니까?", "교재 제작비는 몇 원입니까?");
        assertThat(BizQuestionFixService.targets(bp("Q4", "400000", "480000"), TRAP, q)).containsOnlyKeys("Q4");
        assertThat(BizQuestionFixService.targets(bp("결론", "400000", "480000"), TRAP, q)).isEmpty();
    }

    @Test
    @DisplayName("문서에 기준 말이 없으면 일반 말로 대체하지 않고, 고친 문장은 주어진 기준 말만 쓴다")
    void onlyDocumentWordsAreInserted() {
        BlueprintDto bp = bp("Q4", "400000", "480000");
        String old = "교재 제작비는 몇 원입니까?";
        var q = questions("외부 교육실이 필요한 건명은 무엇입니까?", old);
        assertThat(BizQuestionFixService.fix(null, TaskPipelineService.Stage.QUESTIONS, bp, TRAP, q, "본문에는 기준 말이 없음")).isSameAs(q);
        var generic = new BizSentenceFixDto(List.of(new BizSentenceFixDto.Fix(old, "회사 보고에 기재되는 교재 제작비는 몇 원입니까?")));
        var targets = BizQuestionFixService.targets(bp, TRAP, q);
        assertThat(BizQuestionFixService.apply(q, generic, targets, List.of(), List.of("월보")).questions().get(1).content()).isEqualTo(old);
        var real = new BizSentenceFixDto(List.of(new BizSentenceFixDto.Fix(old, "월보에 기재되는 교재 제작비는 몇 원입니까?")));
        assertThat(BizQuestionFixService.apply(q, real, targets, List.of(), List.of("월보")).questions().get(1).content()).startsWith("월보에 기재되는");
    }

    @Test
    @DisplayName("335: 지난 값이 문서에 있고 다른 규칙이면 값이 달라 규칙이 정해진 것으로 보고, 규칙 설명 부족 M2 지적을 버린다")
    void pastValueSettlesKeyViolation() {
        BlueprintDto bp = bp("Q3", "75%", "88.75%");
        var docs = List.of(new BizDraftDto.DocDraft("자료/증빙 대조서.pdf", List.of("전월 월보의 종합 이행률은 75%로 마감")));
        assertThat(BizFairnessService.settledByPastValue(bp, docs)).isTrue();
        assertThat(BizFairnessService.settledByPastValue(bp, List.of(new BizDraftDto.DocDraft("자료/증빙 대조서.pdf", List.of("다른 글"))))).isFalse();
        assertThat(BizFairnessService.settledByPastValue(bp("Q3", "75%", "75%"), docs)).isFalse();
        assertThat(BizFairnessService.keyViolationSettled(new Violation("M2", "월보 지표", "question:Q1", "자료에 월보의 계산 방식이 없어 산출법이 하나로 정해지지 않는다", "WRITING"))).isTrue();
        assertThat(BizFairnessService.keyViolationSettled(new Violation("M2", "보기", "choice:Q1:2", "단위가 천 원인데 인정 답은 원", "ANSWER"))).isFalse();
        assertThat(BizFairnessService.keyViolationSettled(new Violation("M5", "x", "y", "계산 방식"))).isFalse();
    }

    @Test
    @DisplayName("답 노출 고침이 보고 기준 말을 지우면 비개발에서는 쓰지 않는다")
    void leakFixKeepsBasisWord() {
        String before = "월보에 기재된 종합 이행률의 상승폭이 가장 큰 권역은 어디입니까?";
        Map<String, String> targets = Map.of(before, "규칙을 말함");
        var drop = new BizSentenceFixDto(List.of(new BizSentenceFixDto.Fix(before, "종합 이행률의 상승폭이 가장 큰 권역은 어디입니까?")));
        assertThat(GateSentenceFixService.accepted(targets, drop, true)).isEmpty();
        assertThat(GateSentenceFixService.accepted(targets, drop, false)).hasSize(1);
    }

    @Test
    @DisplayName("날짜 보정: 마감, 목표, 제출이 든 지난 사실 줄도 대상월 말일로 본다")
    void pastFactLinesCountForBodyDate() {
        assertThat(DocKindService.latestBodyDate(List.of("제목\n\n8월 월보 입고 실적은 70상자로 마감됨."))).endsWith("-08-31");
        assertThat(DocKindService.latestBodyDate(List.of("제목\n\n10월 재고 점검은 예정임."))).isNull();
    }

    @Test
    @DisplayName("정답 키 점검이 시도 3번 실패하면 멈춘다")
    void keyGateFailuresStop() {
        TaskGenProperties props = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);
        RegenBudgetService b = new RegenBudgetService(props, 1.0, 1.0, "BATCH");
        assertThat(b.sameFailureAgain(List.of(new GenCheckResultDto(TaskPipelineService.KEY_GATE, false, "a")))).isFalse();
        assertThat(b.sameFailureAgain(List.of(new GenCheckResultDto("형식", false, "b")))).isFalse();
        assertThat(b.sameFailureAgain(List.of(new GenCheckResultDto(TaskPipelineService.KEY_GATE, false, "c")))).isFalse();
        assertThat(b.sameFailureAgain(List.of(new GenCheckResultDto(TaskPipelineService.KEY_GATE, false, "d")))).isTrue();
        assertThat(b.sameFailDetail()).contains("정답 키 점검");
    }
}
