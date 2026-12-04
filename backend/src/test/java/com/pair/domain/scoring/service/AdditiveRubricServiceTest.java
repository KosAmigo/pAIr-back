package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.RubricService.Method;

/** 가산식 채점 기준표와 점수 계산 (pAIr-docs 평가/채점_개편_설계.md) */
class AdditiveRubricServiceTest {

    private static int gainSum(List<Check> checks, String item) {
        return checks.stream()
                .filter(c -> c.item().equals(item) && !AdditiveRubricService.isPenalty(c.code()) && !AdditiveRubricService.isScale(c.code()))
                .mapToInt(Check::points).sum();
    }

    @Test
    void 항목_배점은_감점식과_같고_합은_100이다() {
        for (boolean dev : new boolean[] {true, false}) {
            List<Check> checks = AdditiveRubricService.checksFor(dev);
            int total = 0;
            for (RubricService.Item item : RubricService.ITEMS) {
                assertThat(gainSum(checks, item.key())).as(item.key() + " dev=" + dev).isEqualTo(item.max());
                total += gainSum(checks, item.key());
            }
            assertThat(total).isEqualTo(100);
        }
    }

    @Test
    void 설계_문서의_배점과_큰_감점() {
        for (boolean dev : new boolean[] {true, false}) {
            List<Check> checks = AdditiveRubricService.checksFor(dev);
            assertThat(points(checks, "A1")).isEqualTo(4);
            assertThat(points(checks, "A2")).isEqualTo(6);
            assertThat(points(checks, "V1")).isEqualTo(6);
            assertThat(points(checks, "K1")).isEqualTo(6);
            assertThat(points(checks, "J1")).isEqualTo(6);
            // 후속 질문 F2 를 끄면(기본) 판정하지 않고 5점을 F1(+2), F3(+3)에 나눔
            // 개발은 F4(PR 설명) 4점이 더 있어 F1 5, F3 6. 설명 항목 합은 둘 다 15
            assertThat(points(checks, "F1")).isEqualTo(dev ? 5 : 8);
            assertThat(points(checks, "F2")).isZero();
            assertThat(points(checks, "F3")).isEqualTo(dev ? 6 : 7);
            assertThat(points(checks, "F1") + points(checks, "F3") + (dev ? points(checks, "F4") : 0)).isEqualTo(15);
            assertThat(AdditiveRubricService.notJudged("F2", false)).isTrue();
            assertThat(AdditiveRubricService.notJudged("F2", true)).isFalse();
            assertThat(AdditiveRubricService.notJudged("F1", false)).isFalse();
            assertThat(points(checks, "R")).isEqualTo(30);
            assertThat(points(checks, "S1")).isEqualTo(5);
            assertThat(points(checks, "S2")).isEqualTo(4);
            assertThat(points(checks, "S3")).isEqualTo(5);
        }
    }

    @Test
    void F2를_켜면_원래_배점으로_돌아가고_항목_합은_그대로다() {
        for (boolean dev : new boolean[] {true, false}) {
            List<Check> checks = AdditiveRubricService.checksFor(dev, true);
            assertThat(points(checks, "F1")).isEqualTo(dev ? 4 : 6);
            assertThat(points(checks, "F2")).isEqualTo(dev ? 4 : 5);
            assertThat(points(checks, "F3")).isEqualTo(dev ? 3 : 4);
            assertThat(gainSum(checks, "potential")).isEqualTo(gainSum(AdditiveRubricService.checksFor(dev), "potential"));
        }
    }

    private static int points(List<Check> checks, String code) {
        return checks.stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow().points();
    }

    @Test
    void 개발은_V2가_자동이고_비개발은_판정이다() {
        assertThat(method(AdditiveRubricService.DEV, "V2")).isEqualTo(Method.AUTO);
        assertThat(method(AdditiveRubricService.BIZ, "V2")).isEqualTo(Method.JUDGE);
        assertThat(method(AdditiveRubricService.DEV, "S2")).isEqualTo(Method.AUTO);
        assertThat(method(AdditiveRubricService.DEV, "S1")).isEqualTo(Method.JUDGE);
    }

    private static Method method(List<Check> checks, String code) {
        return checks.stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow().method();
    }

    @Test
    void 체크_키는_감점식과_겹치지_않고_서로_다르다() {
        HashSet<String> keys = new HashSet<>();
        RubricService.CHECKS.forEach(c -> keys.add(RubricService.key(c)));
        for (Check c : AdditiveRubricService.all()) {
            assertThat(keys.add(RubricService.key(c))).as(RubricService.key(c)).isTrue();
            assertThat(c.code().length()).isLessThanOrEqualTo(10);
            assertThat(c.label().length()).isLessThanOrEqualTo(300);
            assertThat(c.track()).isNotEqualTo(RubricService.Track.ALL);
        }
    }

    @Test
    void 판정_체크는_판정_기준을_갖고_자동_체크는_갖지_않는다() {
        for (Check c : AdditiveRubricService.all()) {
            if (c.method() == Method.JUDGE) assertThat(c.judgeHint()).as(c.code()).isNotBlank();
            else assertThat(c.judgeHint()).as(c.code()).isNull();
        }
    }

    @Test
    void g는_결과가_0이면_절반_1이면_전부() {
        assertThat(AdditiveRubricService.g(0)).isEqualTo(0.5);
        assertThat(AdditiveRubricService.g(0.5)).isEqualTo(0.75);
        assertThat(AdditiveRubricService.g(1)).isEqualTo(1.0);
        assertThat(AdditiveRubricService.g(2)).isEqualTo(1.0);
        assertThat(AdditiveRubricService.g(-1)).isEqualTo(0.5);
    }

    @Test
    void 설계_문서의_손_계산과_점수가_맞다() {
        // P6: R 0.5, 과정+설명 55 → g 0.75, 결과 15 → 약 56
        int result = (int) Math.round(30 * 0.5);
        int process = AdditiveRubricService.scale(55, AdditiveRubricService.g(0.5));
        assertThat(result + process).isEqualTo(56);
        // P1: R 0, 과정+설명 5 → 3점
        assertThat(AdditiveRubricService.scale(5, AdditiveRubricService.g(0))).isEqualTo(3);
    }

    @Test
    void 개발_결과는_시작_코드가_통과하는_사례를_뺀다() {
        // 전체 10개 중 시작 코드가 4개 통과: 4개 그대로면 0, 10개 모두 통과하면 1, 7개면 0.5
        assertThat(AdditiveRubricService.devResult(true, 4, 10, 4)).isEqualTo(0.0);
        assertThat(AdditiveRubricService.devResult(true, 10, 10, 4)).isEqualTo(1.0);
        assertThat(AdditiveRubricService.devResult(true, 7, 10, 4)).isEqualTo(0.5);
    }

    @Test
    void 개발_결과는_음수가_없고_컴파일_실패는_0이다() {
        assertThat(AdditiveRubricService.devResult(true, 2, 10, 4)).isEqualTo(0.0);
        assertThat(AdditiveRubricService.devResult(false, 10, 10, 0)).isEqualTo(0.0);
        assertThat(AdditiveRubricService.devResult(true, 0, 0, 0)).isEqualTo(0.0);
    }

    @Test
    void 시작_코드가_전부_통과하는_과제는_전부_통과해야_1이다() {
        assertThat(AdditiveRubricService.devResult(true, 5, 5, 5)).isEqualTo(1.0);
        assertThat(AdditiveRubricService.devResult(true, 4, 5, 5)).isEqualTo(0.0);
    }

    @Test
    void 시작_코드_통과_수가_전체보다_커도_안전하다() {
        assertThat(AdditiveRubricService.devResult(true, 3, 5, 9)).isEqualTo(0.0);
    }

    @Test
    void 빈_답안은_결과를_잴_수_있고_R이_0이며_AI_메시지가_두_번_이하일_때만이다() {
        assertThat(AdditiveRubricService.isEmptyAnswer(true, 0, 0)).isTrue();
        assertThat(AdditiveRubricService.isEmptyAnswer(true, 0, 2)).isTrue();
        assertThat(AdditiveRubricService.isEmptyAnswer(true, 0, 3)).isFalse();
        assertThat(AdditiveRubricService.isEmptyAnswer(true, 0.1, 1)).isFalse();
        assertThat(AdditiveRubricService.isEmptyAnswer(false, 0, 1)).isFalse();
    }

    @Test
    void 채점_방식_이름은_감점식이_기본이고_모르는_값은_막는다() {
        assertThat(AdditiveRubricService.normalize(null)).isEqualTo("deduct");
        assertThat(AdditiveRubricService.normalize("")).isEqualTo("deduct");
        assertThat(AdditiveRubricService.normalize("DEDUCT")).isEqualTo("deduct");
        assertThat(AdditiveRubricService.normalize("additive")).isEqualTo("additive");
        assertThat(AdditiveRubricService.isAdditive("Additive")).isTrue();
        assertThat(AdditiveRubricService.isAdditive(null)).isFalse();
        assertThatThrownBy(() -> AdditiveRubricService.normalize("plus")).isInstanceOf(IllegalArgumentException.class);
    }
}
