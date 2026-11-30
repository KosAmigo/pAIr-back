package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.scoring.service.ScoringService.HiddenCount;
import com.pair.infra.sandbox.CodeRunner.TestCase;

/** 숨은 테스트 집계(D1, D2): 표시(required_, optional_)가 있으면 기존 규칙, 없으면 비율로 감점 */
class HiddenTestCountTest {

    /** 이름 없는 표시 없는 테스트 total 개 중 앞의 failed 개가 실패 */
    private static List<TestCase> plain(int total, int failed) {
        List<TestCase> out = new ArrayList<>();
        for (int i = 0; i < total; i++) out.add(new TestCase("p.HiddenTest.case" + i, i >= failed, null));
        return out;
    }

    private static int d1Cells(int total, int failed) {
        return ScoringService.countHidden(true, plain(total, failed)).d1Cells();
    }

    @Test
    @DisplayName("표시 있는 과제는 기존 규칙: required_ 실패만 D1, optional_ 실패는 D2")
    void markedKeepsOldRule() {
        List<TestCase> t = List.of(
                new TestCase("shop.HiddenOrderTest.required_a", false, null),
                new TestCase("shop.HiddenOrderTest.required_b", true, null),
                new TestCase("shop.HiddenOrderTest.optional_c", false, null),
                new TestCase("shop.HiddenOrderTest.other", false, null)); // 표시 없는 테스트는 세지 않는다
        HiddenCount c = ScoringService.countHidden(true, t);
        assertThat(c.proportional()).isFalse();
        assertThat(c.total()).isEqualTo(2);
        assertThat(c.failed()).isEqualTo(1);
        assertThat(c.optionalFailed()).isTrue();
    }

    @Test
    @DisplayName("optional_ 표시만 있어도 표시 있는 과제로 본다(필수 0개, 비율 규칙 안 씀)")
    void onlyOptionalMarkIsMarked() {
        HiddenCount c = ScoringService.countHidden(true, List.of(new TestCase("x.optional_a", true, null), new TestCase("x.b", false, null)));
        assertThat(c.proportional()).isFalse();
        assertThat(c.total()).isZero();
        assertThat(c.optionalFailed()).isFalse();
    }

    @Test
    @DisplayName("표시 없는 과제: 경계값 0/11, 2/5, 9/11, 11/11")
    void unmarkedBoundaries() {
        assertThat(ScoringService.countHidden(true, plain(11, 0)).proportional()).isTrue();
        assertThat(d1Cells(11, 0)).isZero();   // 0칸 → 감점 없음
        assertThat(d1Cells(5, 2)).isEqualTo(2); // 1.6 → 2칸 → -10
        assertThat(d1Cells(11, 9)).isEqualTo(3); // 3.27 → 3칸 → -15
        assertThat(d1Cells(11, 11)).isEqualTo(4); // 전부 실패 → 4칸 → -20
    }

    @Test
    @DisplayName("반올림은 0.5 에서 올림: 1/8 = 0.5 → 1칸, 3/8 = 1.5 → 2칸, 1/11 = 0.36 → 0칸")
    void rounding() {
        assertThat(d1Cells(8, 1)).isEqualTo(1);
        assertThat(d1Cells(8, 3)).isEqualTo(2);
        assertThat(d1Cells(8, 5)).isEqualTo(3); // 2.5 → 3
        assertThat(d1Cells(11, 1)).isZero();
        assertThat(d1Cells(10, 10)).isEqualTo(4);
    }

    @Test
    @DisplayName("표시 없는 과제는 D2 해당 없음(optionalFailed 항상 false), 실패가 있어도 통과 처리")
    void unmarkedHasNoOptionalDeduction() {
        assertThat(ScoringService.countHidden(true, plain(5, 5)).optionalFailed()).isFalse();
    }

    @Test
    @DisplayName("컴파일 실패(기존 4/4 실패, D2 걸림)와 테스트 0개(감점 없음)는 기존대로")
    void compileFailureAndEmpty() {
        HiddenCount broken = ScoringService.countHidden(false, List.of());
        assertThat(broken.proportional()).isFalse();
        assertThat(broken.total()).isEqualTo(4);
        assertThat(broken.failed()).isEqualTo(4);
        assertThat(broken.optionalFailed()).isTrue();
        HiddenCount none = ScoringService.countHidden(true, List.of());
        assertThat(none.proportional()).isFalse();
        assertThat(none.failed()).isZero();
        assertThat(none.d1Cells()).isZero();
    }
}
