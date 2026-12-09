package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PlantedContradictionSupportTest {

    static GateEvalSupport.Loaded biz() {
        var doc = new BizDraftDto.DocDraft("자료/보고서.pdf", List.of("강남 지점의 1월 매출 합계는 2,000원입니다.", "마감일은 2026-03-10 입니다. 담당 인원은 12명."));
        var csv = new DevDraftDto.FileDraft("자료/매출.csv", "날짜,지점,매출\n2026-01-03,강남,1200\n2026-01-04,강남,800\n");
        var d = new BizDraftDto("제목", "요약", "code", "cat", List.of("강남 지점의 1월 매출은 2,000원이고 마감일은 2026-03-10 이다."), List.of("보고서와 매출표를 대조한다."), List.of(),
                List.of(doc), List.of(csv), "", null, List.of());
        return new GateEvalSupport.Loaded("BIZ", 20, null, null, d);
    }

    @Test
    @DisplayName("과제 글에도 적힌 값 하나를 한 파일에서만 바꾸고, 바꾼 값은 과제 어디에도 없던 값이다")
    void plantsOneValue() {
        var p = PlantedContradictionSupport.plant(biz(), 0).orElseThrow();
        var spot = p.spot();
        assertThat(spot.original()).isEqualTo("2026-03-10");
        assertThat(spot.changed()).isEqualTo("2026-03-13");
        assertThat(spot.path()).isEqualTo("자료/보고서.pdf");
        assertThat(spot.other()).isEqualTo("task/description.md");
        assertThat(PlantedContradictionSupport.where(p.loaded(), "2026-03-13")).containsOnlyKeys("자료/보고서.pdf").containsValue(1);
        assertThat(PlantedContradictionSupport.where(p.loaded(), "2026-03-10")).containsOnlyKeys("task/description.md");
        assertThat(p.loaded().biz().csvFiles().getFirst().content()).isEqualTo(biz().biz().csvFiles().getFirst().content());
    }

    private static GateEvalSupport.Loaded withDoc(String page, String description) {
        var doc = new BizDraftDto.DocDraft("자료/보고서.pdf", List.of(page));
        var d = new BizDraftDto("제목", "요약", "code", "cat", List.of(description), List.of("자료를 대조한다."), List.of(),
                List.of(doc), List.of(), "", null, List.of());
        return new GateEvalSupport.Loaded("BIZ", 20, null, null, d);
    }

    @Test
    @DisplayName("쉼표, 점, 괄호 바로 뒤에 붙은 날짜와 숫자도 후보로 고른 값이 실제로 바뀐다")
    void plantsValueNextToPunctuation() {
        String[][] cases = {
                {"마감일은 2026-03-10, 담당자는 김씨입니다.", "마감일은 2026-03-10 이다.", "2026-03-10", "2026-03-13"},
                {"담당자가 정한 기한은 2026-03-10.", "기한은 2026-03-10 이다.", "2026-03-10", "2026-03-13"},
                {"기한(2026-03-10) 안에 제출한다.", "기한은 2026-03-10 이다.", "2026-03-10", "2026-03-13"},
                {"신청 인원은 120, 합격 인원은 7입니다.", "신청 인원은 120 이다.", "120", "123"},
                {"신청 인원은 120. 합격 인원은 7입니다.", "신청 인원은 120 이다.", "120", "123"},
                {"신청 인원(120) 이다.", "신청 인원은 120 이다.", "120", "123"},
                {"총액은 1,250, 비용은 적다.", "총액은 1,250 이다.", "1,250", "1,253"}};
        for (String[] c : cases) {
            var p = PlantedContradictionSupport.plant(withDoc(c[0], c[1]), 0).orElseThrow(() -> new AssertionError(c[0]));
            assertThat(p.spot().original()).as(c[0]).isEqualTo(c[2]);
            assertThat(p.spot().changed()).isEqualTo(c[3]);
            assertThat(PlantedContradictionSupport.where(p.loaded(), c[3])).as(c[0]).containsOnlyKeys("자료/보고서.pdf");
            assertThat(PlantedContradictionSupport.where(p.loaded(), c[2])).as(c[0]).doesNotContainKey("자료/보고서.pdf");
        }
    }

    @Test
    @DisplayName("숫자 사이에 낀 쉼표와 점은 값의 일부로 본다(3,120 속의 120은 따로 안 고른다)")
    void innerSeparatorsStayPartOfValue() {
        assertThat(PlantedContradictionSupport.plant(withDoc("합계는 3,120입니다.", "합계는 3,120 이다."), 0).orElseThrow().spot().original()).isEqualTo("3,120");
        assertThat(PlantedContradictionSupport.plant(withDoc("점수는 3.120입니다.", "점수는 3.120 이다."), 0).orElseThrow().spot().original()).isEqualTo("3.120");
    }

    @Test
    @DisplayName("같은 입력과 번호면 같은 사본, 번호가 다르면 다른 값, 쓸 값이 없으면 비어 있다")
    void deterministicVariants() {
        assertThat(PlantedContradictionSupport.plant(biz(), 0).orElseThrow().spot()).isEqualTo(PlantedContradictionSupport.plant(biz(), 0).orElseThrow().spot());
        var second = PlantedContradictionSupport.plant(biz(), 1).orElseThrow().spot();
        assertThat(second.original()).isNotEqualTo("2026-03-10");
        assertThat(PlantedContradictionSupport.plant(biz(), 50)).isEmpty();
    }

    @Test
    @DisplayName("값 바꾸기: 날짜는 3일, 숫자는 끝자리(쉼표 유지)")
    void changeValues() {
        assertThat(PlantedContradictionSupport.change("2026-03-10")).isEqualTo("2026-03-13");
        assertThat(PlantedContradictionSupport.change("2026-03-28")).isEqualTo("2026-03-25");
        assertThat(PlantedContradictionSupport.change("1,250")).isEqualTo("1,253");
        assertThat(PlantedContradictionSupport.change("1307")).isEqualTo("1300");
    }

    @Test
    @DisplayName("적중은 지적의 글에 바꾼 값이 들어 있을 때")
    void hit() {
        var spot = PlantedContradictionSupport.plant(biz(), 0).orElseThrow().spot();
        assertThat(PlantedContradictionSupport.hit(spot, List.of(new Violation("C2", "마감일은 2026-03-13 입니다" + ConsistencyAgentService.JOIN + "마감일 2026-03-10", "x", "y")))).isTrue();
        assertThat(PlantedContradictionSupport.hit(spot, List.of(new Violation("C2", "다른 곳 1,200", "x", "y")))).isFalse();
    }

    @Test
    @DisplayName("에이전트 지적의 두 곳 중 한 곳이라도 정답 인용과 같으면 적중으로 센다")
    void agentQuoteMatchesEitherPlace() {
        var gold = new GateEvalSupport.GoldTask("violation", java.nio.file.Path.of("x"), "BIZ", 20,
                List.of(new GateEvalSupport.GoldItem("CONSISTENCY", "설문 응답자는 120명이고 만족도는 4.2점이다", "자료")), List.of());
        var flag = new Violation("C2", "다른 문장입니다 여기" + ConsistencyAgentService.JOIN + "설문 응답자는 120명이고 만족도는 4.2점이다", "a:1 ↔ b:2", "why");
        assertThat(GateEvalSupport.score(gold, GateEvalSupport.EvalGate.CONSISTENCY_AGENT, List.of(flag)).hits()).isEqualTo(1);
    }

    @Test
    @DisplayName("평가 표: 방식별 적중, 오탐 과제 수, 토큰과 비용 평균")
    void evalTable() {
        var runs = List.of(
                new ConsistencyEvalSupport.Run("a", "violation", "classic", 1, 0, 2, 1000, 100, 0.01, true, List.of()),
                new ConsistencyEvalSupport.Run("a", "violation", "agent", 1, 1, 1, 9000, 900, 0.10, true, List.of()),
                new ConsistencyEvalSupport.Run("b+planted", "planted", "agent", 1, 1, 2, 11000, 1100, 0.12, true, List.of()),
                new ConsistencyEvalSupport.Run("c", "clean", "classic", 0, 0, 1, 1000, 100, 0.01, true, List.of()),
                new ConsistencyEvalSupport.Run("c", "clean", "agent", 0, 0, 0, 10000, 1000, 0.11, false, List.of("판정 못 함")));
        String md = ConsistencyEvalSupport.markdown(runs, "test");
        assertThat(md).contains("| classic | 0/1 | 0/0 | 0/1 | 1/1 | 0 | 0 |");
        assertThat(md).contains("| agent | 1/1 | 1/1 | 2/2 | 0/1 | 1 | 1 |");
    }
}
