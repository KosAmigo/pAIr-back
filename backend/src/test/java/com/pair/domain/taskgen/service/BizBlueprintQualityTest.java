package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 2026-11-30 설계도 감사: BIZ 설계도 품질 검사(기본 해석 답, 근거 숫자, CSV 옮김, 배경 사실, B5 배정, 문항 편중) */
class BizBlueprintQualityTest {

    private static final ObjectMapper JSON = new ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final String TRAP = "[B9 실적 정의] 취소 제외 순전환";

    private static BlueprintDto example() throws Exception {
        return BlueprintService.normalized(JSON.readValue(TaskPromptService.BIZ_EXAMPLE, BizBlueprintDto.class).toBlueprint(), true);
    }

    private static BlueprintDto withFlaws(BlueprintDto b, List<BlueprintDto.Flaw> flaws) {
        return new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), flaws,
                b.judgments(), b.trapKeywords(), b.conclusion(), b.tables(), b.figures(), b.docs(), b.questionPlan(), b.cases(), b.neededFiles(), b.fillers());
    }

    private static BlueprintDto withFacts(BlueprintDto b, List<BlueprintDto.Fact> facts) {
        return new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), facts, b.examples(), b.flaws(),
                b.judgments(), b.trapKeywords(), b.conclusion(), b.tables(), b.figures(), b.docs(), b.questionPlan(), b.cases(), b.neededFiles(), b.fillers());
    }

    private static BlueprintDto.Flaw flaw(BlueprintDto b, String what, String defaultAnswer) {
        var f = b.flaws().getFirst();
        return new BlueprintDto.Flaw(what, f.where(), f.evidence(), f.caughtBy(), defaultAnswer, null);
    }

    @Test
    @DisplayName("프롬프트의 BIZ 예는 품질 검사를 통과한다(예가 규칙을 어기면 모델이 그대로 따라 한다)")
    void exampleIsClean() throws Exception {
        assertThat(BizBlueprintService.qualityProblems(example(), 40, TRAP)).isEmpty();
    }

    @Test
    @DisplayName("기본 해석 답이 없거나 정답과 같으면 걸린다(g26·g27: 정답 해석이 AI 기본 해석인 함정)")
    void defaultAnswerMustDiffer() throws Exception {
        BlueprintDto b = example();
        assertThat(BizBlueprintService.qualityProblems(withFlaws(b, List.of(flaw(b, "B9 x", null))), 40, TRAP)).anyMatch(p -> p.contains("defaultAnswer"));
        assertThat(BizBlueprintService.qualityProblems(withFlaws(b, List.of(flaw(b, "B9 x", "400"))), 40, TRAP)).anyMatch(p -> p.contains("AI 기본 해석의 답과 같습니다"));
        assertThat(BizBlueprintService.qualityProblems(withFlaws(b, List.of(flaw(b, "B9 x", "400건"))), 40, TRAP)).anyMatch(p -> p.contains("같습니다"));
    }

    @Test
    @DisplayName("객관식 함정 문항은 기본 해석의 답이 보기에 있어야 한다")
    void defaultAnswerInChoices() throws Exception {
        BlueprintDto b = example();
        var f = new BlueprintDto.Flaw("B9 x", b.flaws().getFirst().where(), b.flaws().getFirst().evidence(), "Q1", "여름 캠페인만 배정 후보로 정한다.", null);
        assertThat(BizBlueprintService.qualityProblems(withFlaws(b, List.of(f)), 40, TRAP)).noneMatch(p -> p.contains("보기에"));
        var g = new BlueprintDto.Flaw("B9 x", b.flaws().getFirst().where(), b.flaws().getFirst().evidence(), "Q1", "아무도 아닌 보기", null);
        assertThat(BizBlueprintService.qualityProblems(withFlaws(b, List.of(g)), 40, TRAP)).anyMatch(p -> p.contains("보기에 AI 기본 해석의 답"));
    }

    @Test
    @DisplayName("근거 문장 하나에 값 숫자가 3개 이상이면 걸린다(g26: 지난 사례의 입력과 결과가 한 문장)")
    void evidenceWithManyNumbers() throws Exception {
        BlueprintDto b = example();
        var f = b.flaws().getFirst();
        var bad = new BlueprintDto.Flaw(f.what(), f.where(), "개선 전 참여 500, 개선 후 600, 개선지수 20퍼센트로 적혀 있다.", f.caughtBy(), f.wrongAnswer(), null);
        assertThat(BizBlueprintService.qualityProblems(withFlaws(b, List.of(bad)), 40, TRAP)).anyMatch(p -> p.contains("값 숫자가 3개"));
        assertThat(BizBlueprintService.valueNumbers("7월 3일 2쪽에 1,050건과 25.0퍼센트")).containsExactly("1050", "25");
    }

    @Test
    @DisplayName("사람 행동만 적은 배경 사실이 상한을 넘으면 걸린다(g28: 경고에 21개)")
    void backgroundFactsLimit() throws Exception {
        BlueprintDto b = example();
        var facts = new ArrayList<>(b.facts());
        for (String team : List.of("가", "나", "다", "라", "마", "바", "사", "아")) facts.add(new BlueprintDto.Fact(team + "팀은 안건을 정리해 회신했다.", "자료/운영 메모.pdf"));
        assertThat(BizBlueprintService.qualityProblems(withFacts(b, facts), 40, TRAP)).anyMatch(p -> p.contains("숫자가 없는 배경 사실") || p.contains("배경 사실이"));
        assertThat(BizBlueprintService.qualityProblems(withFacts(b, facts), 60, TRAP)).anyMatch(p -> p.contains("숫자가 없는 배경 사실"));
        assertThat(BizBlueprintService.maxBackgroundFacts(20)).isEqualTo(6);
        assertThat(BizBlueprintService.maxBackgroundFacts(60)).isEqualTo(14);
    }

    @Test
    @DisplayName("CSV 칸 값을 옮겨 적은 사실이 3개 이상이면 걸린다(g26: PDF 하나로 풀림)")
    void csvRestated() throws Exception {
        BlueprintDto b = example();
        var facts = new ArrayList<>(b.facts());
        facts.add(new BlueprintDto.Fact("새봄 1월 방문자는 10000명이었다.", "자료/운영 메모.pdf"));
        facts.add(new BlueprintDto.Fact("여름 6월 전환은 520건이었다.", "자료/운영 메모.pdf"));
        facts.add(new BlueprintDto.Fact("새봄 3월 전환은 400건이었다.", "자료/운영 메모.pdf"));
        assertThat(BizBlueprintService.qualityProblems(withFacts(b, facts), 40, TRAP)).anyMatch(p -> p.contains("CSV 칸 값을 그대로"));
    }

    @Test
    @DisplayName("누계 대 월별 값(B5)은 배정된 과제에서만 쓸 수 있다")
    void cumulativeOnlyWhenAssigned() throws Exception {
        BlueprintDto b = example();
        var b5 = flaw(b, "B5 누계 표를 월별 값으로 읽는다", b.flaws().getFirst().wrongAnswer());
        assertThat(BizBlueprintService.qualityProblems(withFlaws(b, List.of(b5)), 40, TRAP)).anyMatch(p -> p.contains("B5"));
        assertThat(BizBlueprintService.qualityProblems(withFlaws(b, List.of(b5)), 40, "[B5 누계 대 월별 값] x")).noneMatch(p -> p.contains("B5"));
    }
}
