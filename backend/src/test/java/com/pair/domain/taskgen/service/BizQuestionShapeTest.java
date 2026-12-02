package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.taskgen.dto.BlueprintDto;

class BizQuestionShapeTest {

    private static BlueprintDto.Case choice(String name, String ask, String expected, List<String> choices) {
        return new BlueprintDto.Case(name, "상황", expected, "근거", ask, choices, false);
    }

    private static BlueprintDto bp(BlueprintDto.Case... cases) {
        return new BlueprintDto("t", "s", "c", "BIZ", List.of(), "상황", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, List.of(), List.of(), List.of(),
                List.of(), List.of(cases), List.of(), List.of());
    }

    @Test
    @DisplayName("보기 모양: 오답은 모두 두 모임인데 정답만 한 모임이면 잡는다")
    void answerStandsOutByItemCount() {
        var c = choice("Q1", "심사를 통과한 모임", "한빛모임", List.of("한빛모임", "새봄모임, 가온모임", "다온모임, 누리모임", "해든모임, 아라모임"));
        assertThat(BizQuestionService.choiceShapeProblem(c)).contains("Q1").contains("항목이 1개").contains("모두 2개");
        var fixed = choice("Q1", "심사를 통과한 모임", "한빛모임", List.of("한빛모임", "새봄모임", "다온모임", "해든모임"));
        assertThat(BizQuestionService.choiceShapeProblem(fixed)).isNull();
        var twoNames = choice("Q1", "심사를 통과한 모임", "한빛모임, 새봄모임", List.of("한빛모임, 새봄모임", "가온모임과 다온모임", "누리모임 및 해든모임", "아라모임, 우진모임"));
        assertThat(BizQuestionService.choiceShapeProblem(twoNames)).isNull();
    }

    @Test
    @DisplayName("보기 모양: 정답만 단위나 길이가 다르면 잡는다")
    void answerStandsOutByUnitOrLength() {
        var unit = choice("Q2", "합계", "400건", List.of("400건", "380원", "420원", "450원"));
        assertThat(BizQuestionService.choiceShapeProblem(unit)).contains("단위");
        var sameUnit = choice("Q2", "합계", "400건", List.of("400건", "380건", "420건", "450건"));
        assertThat(BizQuestionService.choiceShapeProblem(sameUnit)).isNull();
        var length = choice("Q3", "결론", "기준 미달이라 대상에서 제외하고 다음 분기에 다시 심사한다", List.of("기준 미달이라 대상에서 제외하고 다음 분기에 다시 심사한다", "대상 유지", "대상 제외", "보류"));
        assertThat(BizQuestionService.choiceShapeProblem(length)).contains("길이");
    }

    @Test
    @DisplayName("같은 답을 다르게 묻는 문항: 통과한 모임은 어디 / 몇 개를 잡는다")
    void sameAnswerAskedTwice() {
        var which = choice("Q1", "통과 기준을 충족한 모임은 어디인가", "한빛모임", List.of("한빛모임", "새봄모임", "다온모임", "해든모임"));
        var count = choice("Q2", "통과 기준을 충족한 모임은 몇 개인가", "1", List.of());
        assertThat(BizQuestionService.sameAnswerProblems(bp(which, count))).hasSize(1).first().asString().contains("Q1와 Q2");
        var other = choice("Q2", "지원금 합계는 얼마인가", "4800", List.of());
        assertThat(BizQuestionService.sameAnswerProblems(bp(which, other))).isEmpty();
        var otherCount = choice("Q2", "취소된 신청은 몇 건인가", "3", List.of());
        assertThat(BizQuestionService.sameAnswerProblems(bp(which, otherCount))).isEmpty();
    }
}
