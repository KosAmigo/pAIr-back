package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.service.BoundaryMutantService.Mutant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** M3: 경계 비교를 바꾼 변형 만들기와 오탐 막기 */
class BoundaryMutantServiceTest {

    private static final String START = """
            class Policy {
                boolean pays(long total) {
                    return total > 500000;
                }
                long sum(java.util.List<Long> xs) {
                    long s = 0;
                    for (int i = 0; i < xs.size(); i++) s += xs.get(i);
                    return s;
                }
            }
            """;

    private static List<FileDraft> files(String content) {
        return List.of(new FileDraft("src/Policy.java", content));
    }

    private static List<String> afters(List<Mutant> m) {
        return m.stream().map(x -> x.after().strip()).toList();
    }

    @Test
    @DisplayName("정답이 바꾼 줄의 비교 연산자와 설명에 나온 경계 상수를 바꾼 변형을 만든다")
    void operatorsAndConstants() {
        String solution = START.replace("total > 500000", "total >= minimum && total > 1700");
        List<Mutant> m = BoundaryMutantService.mutants(files(START), files(solution), "최소 지급액 이상이면 지급한다. 1700원 이상");

        assertThat(afters(m)).contains("return total > minimum && total > 1700;", "return total >= minimum && total >= 1700;", "return total >= minimum && total > 1701;",
                "return total >= minimum && total > 1699;");
        assertThat(m).allMatch(x -> x.content().contains("for (int i = 0; i < xs.size(); i++)"), "바꾸지 않은 줄은 그대로");
    }

    @Test
    @DisplayName("시각 마감은 isAfter 를 !isBefore 로 뒤집고 설명에 나온 시각의 분을 한 칸 옮긴다")
    void timeCutoff() {
        String start = "class P { java.time.LocalDate day(java.time.LocalDateTime t) { return t.toLocalDate(); } }";
        String solution = "class P { java.time.LocalDate day(java.time.LocalDateTime t) { return t.toLocalTime().isAfter(java.time.LocalTime.of(17, 20)) ? t.toLocalDate().plusDays(1) : t.toLocalDate(); } }";
        List<Mutant> m = BoundaryMutantService.mutants(files(start), files(solution), "17:20 이후 접수는 다음 날");

        assertThat(afters(m)).anyMatch(s -> s.contains("!t.toLocalTime().isBefore(java.time.LocalTime.of(17, 20))"));
        assertThat(afters(m)).anyMatch(s -> s.contains("LocalTime.of(17, 19)")).anyMatch(s -> s.contains("LocalTime.of(17, 21)"));
    }

    @Test
    @DisplayName("오탐 방지: 경계 함정이 아닌 과제(반복문, 크기 비교, 0 비교, 바꾸지 않은 줄)는 변형이 없다")
    void noMutantsForNonBoundaryTask() {
        String solution = START.replace("return s;", "long avg = xs.isEmpty() ? 0 : s / xs.size();\n        if (s > 0) s += avg;\n        for (int k = 0; k < 3; k++) s += k;\n        return s;");
        // 설명에 경계 말과 숫자가 있어도, 새로 쓴 줄에 경계 비교가 없다. 시작 코드에 있던 total > 500000 은 바꾸지 않은 줄이다
        assertThat(BoundaryMutantService.mutants(files(START), files(solution), "합계 이상이면 500000 초과")).isEmpty();
    }

    @Test
    @DisplayName("설명에 경계 말이 없으면 연산자는, 자료에 없는 값이면 상수는 바꾸지 않는다")
    void gatedByMaterials() {
        String solution = START.replace("total > 500000", "total > limit && total > 1700");
        assertThat(BoundaryMutantService.mutants(files(START), files(solution), "합계를 계산한다. 값은 1700")).extracting(Mutant::after)
                .noneMatch(s -> s.contains(">=")).anyMatch(s -> s.contains("1701"));
        assertThat(BoundaryMutantService.mutants(files(START), files(solution), "합계를 계산한다")).isEmpty();
    }

    @Test
    @DisplayName("경계 변형 검사가 남으면 사례 단계만 다시 돌고, 설계도의 망설임 문장은 설계도 문제로 잡는다")
    void owners() {
        var r = new com.pair.domain.taskgen.dto.GenCheckResultDto(BoundaryMutantService.CHECK, false, "x");
        assertThat(DevOutputRunService.owners(r, List.of())).containsExactly(com.pair.domain.taskgen.service.TaskPipelineService.Stage.CASES);

        var plan = OutputTaskFixtures.blueprint();
        assertThat(DevOutputRunService.hesitationProblems(plan)).isEmpty();
        var judgments = List.of(new com.pair.domain.taskgen.dto.BlueprintDto.Judgment("q", "한 차례 수작업으로 안내했지만 맞았는지 확신이 없다.", List.of()));
        var bad = new com.pair.domain.taskgen.dto.DevOutputBlueprintDto(plan.title(), plan.summary(), plan.code(), plan.category(), plan.competencies(), plan.scenario(), plan.api(),
                plan.facts(), plan.flaws(), judgments, plan.trapKeywords(), plan.commandList(), plan.cases(), plan.neededFiles(), plan.fillers(), plan.artifactList());
        assertThat(DevOutputRunService.hesitationProblems(bad)).hasSize(1);
    }

    @Test
    @DisplayName("판단 지점 근거에 화자가 자신이 없다고 말하는 문장을 잡고, 보통 문장은 잡지 않는다")
    void hesitationSentences() {
        assertThat(OutputQualityService.hesitations("한 차례 수작업으로 안내했지만 맞았는지 확신이 없다. 다음 줄")).hasSize(1);
        assertThat(OutputQualityService.hesitations("이서연은 기준을 확신하지 못한다고 적었다.")).hasSize(1);
        assertThat(OutputQualityService.hesitations("이 값이 맞는지 자신이 없다")).hasSize(1);
        assertThat(OutputQualityService.hesitations("고객센터는 6,000원으로 안내했고 정산팀은 5,000원으로 처리했다. 자신 있는 담당자가 확인했다.")).isEmpty();
        assertThat(OutputQualityService.hesitation("확신이 서지 않는다").ok()).isFalse();
    }
}
