package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.pair.infra.ai.Judge;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.ScoringService.CheckVerdict;
import com.pair.domain.task.dto.TicketDto;

/** 개발 과제 채점 체크가 업무 티켓 형식에 맞는지: 옛 NOTES.md 가정 제거, PR 설명 체크(F4), 지어낸 근거 막기, 숨은 사례 설명 */
class DevTicketChecksTest {

    private static TicketDto ticket(String... acceptance) {
        return new TicketDto("PAIR-100", "제목", "진행 중", "보통", "박민호(운영지원팀)", "나", "오늘", List.of("배경"), List.of(acceptance), List.of("a", "b"));
    }

    @Test
    void 개발_가산식_체크_설명에_NOTES와_핵심_원인_가정이_없다() {
        for (Check c : AdditiveRubricService.DEV) {
            String text = c.label() + " " + c.judgeHint();
            assertThat(text).as(c.code()).doesNotContain("NOTES").doesNotContain("핵심 원인");
        }
        assertThat(RubricService.CHECKS.stream().filter(c -> c.track() != RubricService.Track.BIZ).map(c -> c.judgeHint() == null ? "" : c.judgeHint()))
                .noneMatch(h -> h.contains("핵심 원인(가장 중요하다고"));
    }

    @Test
    void F4는_개발에만_있고_정답_설명의_수정_내용과_처리_방침으로_판정한다() {
        Check f4 = AdditiveRubricService.DEV.stream().filter(c -> c.code().equals("F4")).findFirst().orElseThrow();
        assertThat(f4.item()).isEqualTo("potential");
        assertThat(f4.points()).isEqualTo(4);
        assertThat(f4.judgeHint()).contains("PR 설명").contains("수정 내용").contains("처리 방침");
        assertThat(AdditiveRubricService.BIZ).noneMatch(c -> c.code().equals("F4"));
    }

    @Test
    void 설명_항목_배점_합은_개발_비개발_모두_15() {
        for (boolean dev : new boolean[] {true, false}) {
            int sum = AdditiveRubricService.checksFor(dev).stream().filter(c -> c.item().equals("potential") && c.code().startsWith("F"))
                    .mapToInt(Check::points).sum();
            assertThat(sum).as(dev ? "dev" : "biz").isEqualTo(15);
        }
    }

    @Test
    void 완료_조건에_PR_설명류_줄이_있을_때만_F4를_적용한다() {
        assertThat(AdditiveRubricService.needsPrNote(ticket("환불 기준을 정해 PR 설명에 한 줄로 남긴다"))).isTrue();
        assertThat(AdditiveRubricService.needsPrNote(ticket("처리 방식을 작업 메모에 적는다"))).isTrue();
        assertThat(AdditiveRubricService.needsPrNote(ticket("출력이 예시와 같다"))).isFalse();
        assertThat(AdditiveRubricService.needsPrNote(null)).isFalse();
    }

    @Test
    void F4를_적용하지_않으면_다른_체크_비율로_배점을_환산한다() {
        assertThat(AdditiveRubricService.prNoteShare(11, 11, 4)).isEqualTo(4);
        assertThat(AdditiveRubricService.prNoteShare(0, 11, 4)).isZero();
        assertThat(AdditiveRubricService.prNoteShare(5, 10, 4)).isEqualTo(2);
        assertThat(AdditiveRubricService.prNoteShare(0, 0, 4)).isZero();
    }

    @Test
    void 판정_이유가_과제에_없는_말을_따옴표로_짚으면_근거_없음이_된다() {
        String corpus = "주문 접수 시각이 18시를 넘으면 다음 날로 센다. 생일 당일은 0원이다.";
        assertThat(AdditiveRubricService.unsupportedQuotes("원인은 \"상품별 잠금 순서 교착\" 입니다", corpus)).containsExactly("상품별 잠금 순서 교착");
        assertThat(AdditiveRubricService.unsupportedQuotes("\"생일 당일은 0원\"이라고 설명함", corpus)).isEmpty();
        assertThat(AdditiveRubricService.unsupportedQuotes("따옴표 없는 이유", corpus)).isEmpty();
    }

    @Test
    void 지어낸_근거가_든_판정은_근거를_비워_NO_EVIDENCE가_된다() {
        Check f4 = AdditiveRubricService.DEV.stream().filter(c -> c.code().equals("F4")).findFirst().orElseThrow();
        Judge judge = new FakeJudge();
        Map<String, CheckVerdict> m = new HashMap<>();
        m.put("F4", new CheckVerdict("F4", true, 0, List.of("Q1"), "\"상품별 잠금 순서 교착\"을 설명함"));
        Map<Judge, Map<String, CheckVerdict>> byJudge = new HashMap<>();
        byJudge.put(judge, m);

        int dropped = ScoringService.dropInventedEvidence(byJudge, "생일 당일은 0원이다");

        assertThat(dropped).isEqualTo(1);
        var outcome = ScoringService.combineAdditive(f4, byJudge);
        assertThat(outcome.status()).isEqualTo("NO_EVIDENCE");
        assertThat(outcome.deducted()).isEqualTo(f4.points());
    }

    @Test
    void 숨은_사례_설명은_짧은_한글로_입력_첫_줄이나_주석을_쓴다() {
        assertThat(ScoringService.caseLabel("required_1", "# 생일 당일 주문\nCHECK 2026-06-13\n")).isEqualTo("필수 사례 1: 생일 당일 주문");
        assertThat(ScoringService.caseLabel("optional_2", "\nORDER 18:00 상품 3\n")).isEqualTo("선택 사례 2: 입력 ORDER 18:00 상품 3");
        assertThat(ScoringService.caseLabel("required_3", null)).isEqualTo("필수 사례 3");
        assertThat(ScoringService.caseLabel("required_4", "X".repeat(80))).hasSizeLessThan(70).endsWith("…");
        assertThat(ScoringService.caseLabel("custom", "a")).isEqualTo("custom: 입력 a");
    }

    private static final class FakeJudge implements Judge {
        public String name() {
            return "fake";
        }

        public String model() {
            return "fake-model";
        }

        public <T> Judge.Result<T> judge(String system, String cachedPrefix, String user, Class<T> type) {
            throw new UnsupportedOperationException();
        }
    }
}
