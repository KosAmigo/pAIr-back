package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.DevDraftDto.AltSolution;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.service.BoundaryMutantService.Mutant;
import com.pair.domain.taskgen.service.BoundaryMutantService.Survivors;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 19차 검토(개발): 동치 변형 오탐, 경계 재작성의 결함 사례 보호, 판단 지점 다른 선택, 계획 어긋남 */
class TaskgenReview19Test {

    private static OutputCaseDto c(String name, boolean flaw) {
        return new OutputCaseDto(name, "t", flaw, "b", "in", null);
    }

    @Test
    @DisplayName("weekly: isAfter, isBefore, compareTo 로 큰 쪽, 작은 쪽을 고르는 줄은 경계 변형이 동치라 변형을 만들지 않는다")
    void maxMinPickingIsEquivalentWhenEqual() {
        String[] lines = {
            "LocalTime from = arrival.isAfter(breakStart) ? arrival : breakStart;",
            "LocalTime to = departure.isBefore(breakEnd) ? departure : breakEnd;",
            "LocalTime a = !arrival.isBefore(breakStart) ? arrival : breakStart;",
            "LocalTime b = !departure.isAfter(breakEnd) ? departure : breakEnd;",
            "LocalTime c = arrival.compareTo(breakStart) > 0 ? arrival : breakStart;",
            "long d = a > b ? a : b;",
            "LocalTime e = arrival.isAfter(breakStart) ? arrival : other;"};
        for (int i = 0; i < 6; i++) assertThat(BoundaryMutantService.equivalentWhenEqual(lines, i)).as(lines[i]).isTrue();
        assertThat(BoundaryMutantService.equivalentWhenEqual(lines, 6)).isFalse();
    }

    @Test
    @DisplayName("weekly 같은 줄이 정답에 새로 생겨도 변형이 만들어지지 않는다")
    void weeklyLineMakesNoMutant() {
        String start = "class W {\n    long m(java.time.LocalTime arrival, java.time.LocalTime breakStart) {\n        return 0;\n    }\n}\n";
        String solution = "class W {\n    long m(java.time.LocalTime arrival, java.time.LocalTime breakStart) {\n"
                + "        java.time.LocalTime from = arrival.isAfter(breakStart) ? arrival : breakStart;\n        return from.getMinute();\n    }\n}\n";
        assertThat(BoundaryMutantService.mutants(List.of(new FileDraft("src/W.java", start)), List.of(new FileDraft("src/W.java", solution)), "휴게 이후부터 정각까지")).isEmpty();
    }

    @Test
    @DisplayName("자료가 \"18시 00분\" 꼴이어도 시각 상수 변형이 만들어진다")
    void koreanTimeStyleMakesConstantMutants() {
        String start = "class P {\n    boolean late(java.time.LocalTime t) {\n        return false;\n    }\n}\n";
        String solution = "class P {\n    boolean late(java.time.LocalTime t) {\n        return !t.isBefore(java.time.LocalTime.of(18, 0));\n    }\n}\n";
        List<Mutant> m = BoundaryMutantService.mutants(List.of(new FileDraft("src/P.java", start)), List.of(new FileDraft("src/P.java", solution)), "평일 18시 00분부터는 다음 평일 배정");
        assertThat(m).extracting(x -> x.after().strip()).anyMatch(s -> s.contains("LocalTime.of(18, 1)"));
        assertThat(BoundaryMutantService.thresholds(List.of(new FileDraft("src/P.java", start)), List.of(new FileDraft("src/P.java", solution)), "평일 18시 00분부터는 다음 평일 배정")).contains("18:00");
    }

    private static Mutant mutant(String after) {
        return new Mutant("src/R.java", "if (a >= b) return 0;", after, "", "quote");
    }

    @Test
    @DisplayName("repair: 어느 사례도 못 가르는 변형(unproven)은 사례를 다시 쓰게 하지 않고, proven 만 남는다")
    void unprovenIsNotRewritten() {
        Mutant unproven = mutant("if (a > b) return 0;"), proven = mutant("if (a > b + 1) return 0;");
        Survivors s = BoundaryMutantService.demotePersistent(new Survivors(List.of(proven), List.of(unproven)), new HashMap<>());
        assertThat(s.proven()).containsExactly(proven);
        assertThat(s.unproven()).containsExactly(unproven);
        assertThat(BoundaryMutantService.unprovenWarning(s.unproven())).contains("실패로 세지 않았습니다");
    }

    @Test
    @DisplayName("같은 변형이 사례를 두 번 다시 쓴 뒤에도 살아남으면 unproven 으로 내린다")
    void persistentSurvivorIsDemoted() {
        Mutant m = mutant("if (a > b) return 0;");
        Map<String, Integer> seen = new HashMap<>();
        assertThat(BoundaryMutantService.demotePersistent(new Survivors(List.of(m), List.of()), seen).proven()).hasSize(1);
        assertThat(BoundaryMutantService.demotePersistent(new Survivors(List.of(m), List.of()), seen).proven()).hasSize(1);
        Survivors third = BoundaryMutantService.demotePersistent(new Survivors(List.of(m), List.of()), seen);
        assertThat(third.proven()).isEmpty();
        assertThat(third.unproven()).containsExactly(m);
    }

    @Test
    @DisplayName("경계로 다시 쓸 사례는 결함을 겨누지 않는 required 를 먼저 고르고, 피드백에 결함도 겨눠야 한다고 적는다")
    void boundaryRedoPrefersNonFlawCase() {
        assertThat(DevOutputRunService.boundaryRedoPick(List.of(c("required_1", true), c("required_2", false), c("required_3", true))).name()).isEqualTo("required_2");
        assertThat(DevOutputRunService.boundaryRedoPick(List.of(c("required_1", true), c("required_2", true))).name()).isEqualTo("required_2");
        assertThat(BoundaryMutantService.feedback(List.of(mutant("if (a > b) return 0;")))).contains("결함도 계속 겨눠야 합니다");
    }

    @Test
    @DisplayName("seedling: 판단 지점의 다른 선택(동률이면 나중 품목) 풀이가 required 에서 다른 출력을 내면 그 사례를 다시 쓰게 한다")
    void judgmentAlternativeCatchesTie() {
        List<OutputCaseDto> cases = List.of(c("sample_1", false), c("required_7", false), c("required_8", true), c("optional_1", false));
        Map<String, String> base = Map.of("sample_1", "1600", "required_7", "2400", "required_8", "당근 4700", "optional_1", "당근 5000");
        Map<String, String> alt = Map.of("sample_1", "1600", "required_7", "2400", "required_8", "무 4700", "optional_1", "무 5000");
        Map<String, String> p = JudgmentAltService.problems("판단: 동률이면 나중에 접수된 품목", cases, base, alt);
        assertThat(p).containsOnlyKeys("required_8");
        assertThat(p.get("required_8")).contains("당근 4700").contains("무 4700").contains("결함도 계속 겨눠야");
        assertThat(JudgmentAltService.problems("판단: x", cases, base, base)).isEmpty();
    }

    @Test
    @DisplayName("\"판단:\" 풀이는 저장하는 altSolutions 와 나뉜다")
    void judgmentAltsAreSeparated() {
        AltSolution j = new AltSolution("판단: 동률이면 나중 품목", List.of()), s = new AltSolution("해시맵 대신 정렬 사용", List.of());
        assertThat(JudgmentAltService.judgmentOnly(List.of(j, s))).containsExactly(j);
        assertThat(JudgmentAltService.structuralOnly(List.of(j, s))).containsExactly(s);
    }

    @Test
    @DisplayName("계획과 다른 출력이 required 의 절반 이상일 때만 다시 쓰게 하고, 절반 미만이면 비어 있다")
    void planMismatchRewritesOnlyWhenMostDiffer() {
        List<OutputCaseDto> cases = List.of(c("required_1", false), c("required_2", false), c("required_3", false), c("required_4", false));
        Map<String, String> planned = Map.of("required_1", "100", "required_2", "200", "required_3", "300", "required_4", "400");
        Map<String, String> half = Map.of("required_1", "100", "required_2", "200", "required_3", "999", "required_4", "888");
        Map<String, String> one = Map.of("required_1", "100", "required_2", "200", "required_3", "300", "required_4", "888");
        assertThat(DevOutputRunService.planRewrites(planned, cases, half)).containsOnlyKeys("required_3", "required_4");
        assertThat(DevOutputRunService.planRewrites(planned, cases, one)).isEmpty();
        assertThat(DevOutputRunService.planRewrites(planned, cases, half).get("required_3")).contains("새 값").contains("정답 코드가 정");
    }

    @Test
    @DisplayName("사례 쓰기 프롬프트가 계획의 값은 문서 사실이고 기대 출력은 정답 코드가 정한다고 말한다")
    void casesPromptSaysPlanValuesAreFacts() {
        assertThat(OutputPromptService.CASES).contains("NEW values").contains("Code computes the real expected output");
        assertThat(OutputPromptService.answer(40)).contains("Judgment alternatives").contains("판단:");
    }
}
