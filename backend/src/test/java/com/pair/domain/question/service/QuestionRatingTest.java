package com.pair.domain.question.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.pair.domain.task.entity.QuestionChoice;

/** 샘플 응시의 문항 답 글("4. 다온 지역")을 보기로 바꾸는 규칙과 결과 비율 */
class QuestionRatingTest {

    private static List<QuestionChoice> choices() {
        QuestionChoice a = new QuestionChoice(1L, 1, "가람 지역", false);
        QuestionChoice b = new QuestionChoice(1L, 2, "나래 지역", false);
        QuestionChoice c = new QuestionChoice(1L, 3, "다온 지역", true);
        ReflectionTestUtils.setField(a, "id", 11L);
        ReflectionTestUtils.setField(b, "id", 12L);
        ReflectionTestUtils.setField(c, "id", 13L);
        return List.of(a, b, c);
    }

    @Test
    void 보기_번호로_시작하는_답은_그_번호의_보기를_고른다() {
        assertThat(QuestionService.chosenFromText(choices(), "3. 다온 지역")).containsExactly(13L);
        assertThat(QuestionService.chosenFromText(choices(), "1) 가람 지역")).containsExactly(11L);
        assertThat(QuestionService.chosenFromText(choices(), "1, 3. 둘")).containsExactly(11L, 13L);
    }

    @Test
    void 번호가_없으면_보기_내용이_같은_것을_고른다() {
        assertThat(QuestionService.chosenFromText(choices(), "  나래 지역 ")).containsExactly(12L);
        assertThat(QuestionService.chosenFromText(choices(), "없는 보기")).isEmpty();
    }

    @Test
    void 안_푼_문항은_고른_보기가_없다() {
        assertThat(QuestionService.chosenFromText(choices(), null)).isEmpty();
        assertThat(QuestionService.chosenFromText(choices(), "  ")).isEmpty();
    }

    @Test
    void 정답_보기_집합과_같을_때만_맞다() {
        Set<Long> correct = Set.of(13L);
        assertThat(QuestionService.gradeChoice(1, QuestionService.chosenFromText(choices(), "3. 다온 지역"), correct, "", "").correct()).isTrue();
        assertThat(QuestionService.gradeChoice(1, QuestionService.chosenFromText(choices(), "2. 나래 지역"), correct, "", "").correct()).isFalse();
    }

    @Test
    void 결과_비율은_맞은_배점을_전체_배점으로_나눈다() {
        assertThat(new QuestionService.Rating(3, 4).ratio()).isEqualTo(0.75);
        assertThat(new QuestionService.Rating(0, 0).ratio()).isEqualTo(0.0);
    }
}
