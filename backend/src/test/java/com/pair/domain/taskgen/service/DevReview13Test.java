package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.BlueprintDto.Fact;
import com.pair.domain.taskgen.dto.BlueprintDto.Flaw;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import com.pair.domain.taskgen.service.BoundaryMutantService.Mutant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 13차 검토 고치기: 임계값 판정 오탐, 조기 재시작 예산, 필러 번역 누락, hiddenCase 경로, 직전 값과 주말 변형, 한 글자 이름, 영원 */
class DevReview13Test {

    private static BlueprintDto blueprint(List<Fact> facts, List<Flaw> flaws) {
        return new BlueprintDto("t", "s", "c", "k", List.of(), "sc", List.of(), facts, null, flaws, List.of(), List.of(), null, List.of(), List.of(), List.of(), List.of());
    }

    private static Flaw flaw(String what, String wrong) {
        return new Flaw(what, "DiscountPolicy", "기록", "required_1", wrong, "required_2");
    }

    @Test
    @DisplayName("welfare: 함정 태그가 R4(적용 순서)면 '배송료까지 더한', '0 이상으로 제한' 문장이 있어도 임계값 결함이 아니다")
    void taggedNonThresholdIgnoresWords() {
        BlueprintDto b = blueprint(List.of(new Fact("쿠폰 4,000원 적용 기록", "logs/a.log")),
                List.of(flaw("배송료까지 더한 금액에서 복지 지원금을 차감하지만 쿠폰을 먼저 뺀다", "결과를 0 이상으로 제한한다")));
        assertThat(OutputCaseService.thresholdFactProblems(b, "[R4 적용 순서] 쿠폰과 회원 할인")).isEmpty();
    }

    @Test
    @DisplayName("태그가 R1이면 문장에 정각 말이 없어도 임계값 결함으로 보고 사실을 요구한다")
    void taggedThresholdRequiresFacts() {
        BlueprintDto b = blueprint(List.of(new Fact("10시간 이용은 할인 없음", "logs/a.log")), List.of(flaw("연속 이용 경계", "초과 대신 이상")));
        assertThat(OutputCaseService.thresholdFactProblems(b, "[R1 경계 포함 여부] 연속 이용")).isNotEmpty();
    }

    @Test
    @DisplayName("태그가 없으면 값이 붙은 말(72시간 이상, 정각)만 임계값으로 본다. '0 이상으로'와 '까지'는 아니다")
    void untaggedUsesValueWords() {
        BlueprintDto clamp = blueprint(List.of(), List.of(flaw("배송료까지 더한 금액", "결과를 0 이상으로 제한한다")));
        assertThat(OutputCaseService.thresholdFactProblems(clamp, "")).isEmpty();
        BlueprintDto real = blueprint(List.of(), List.of(flaw("72시간 이상이면 감면", "초과로 구현")));
        assertThat(OutputCaseService.thresholdFactProblems(real, "")).isNotEmpty();
        BlueprintDto dot = blueprint(List.of(), List.of(flaw("17시 정각부터 다음 날", "접수 날짜 그대로")));
        assertThat(OutputCaseService.thresholdFactProblems(dot, "")).isNotEmpty();
    }

    @Test
    @DisplayName("조기 재시작은 일반 재시작 예산을 쓰지 않는다")
    void earlyRestartHasOwnBudget() {
        RegenBudgetService budget = new RegenBudgetService(null, 1.0, 1.0, "BATCH");
        assertThat(budget.canEarlyRestart()).isTrue();
        budget.useEarlyRestart();
        assertThat(budget.canEarlyRestart()).isFalse();
        assertThat(budget.canResume(TaskPipelineService.Stage.BLUEPRINT)).isTrue();
        assertThat(budget.decide(false, true, Set.of("test"))).isEqualTo(RegenBudgetService.Redo.RESTART);
        assertThat(budget.budgetRecord()).containsEntry("earlyRestarts", 1).containsEntry("restarts", 0);
    }

    @Test
    @DisplayName("souvenir C++: 필러 번역이 빈 경로, 빈 내용이면 빠진 것으로 본다")
    void missingFillers() {
        List<FileDraft> fillers = List.of(new FileDraft("src/a/Alpha.java", "class Alpha {}"), new FileDraft("src/a/BetaGamma.java", "class BetaGamma {}"));
        List<FileDraft> empty = List.of(new FileDraft("", ""));
        assertThat(TranslationService.missingFillers(fillers, empty)).hasSize(2);
        List<FileDraft> partial = List.of(new FileDraft("src/a/alpha.h", "class Alpha {};"), new FileDraft("src/a/beta_gamma.cpp", "  "));
        assertThat(TranslationService.missingFillers(fillers, partial)).extracting(FileDraft::path).containsExactly("src/a/BetaGamma.java");
        List<FileDraft> full = List.of(new FileDraft("src/a/alpha.cpp", "x"), new FileDraft("src/a/beta_gamma.h", "y"));
        assertThat(TranslationService.missingFillers(fillers, full)).isEmpty();
    }

    @Test
    @DisplayName("빈 경로 파일은 언어판 조립에서 버린다")
    void blankPathDropped() {
        assertThat(TranslationService.distinctByPath(List.of(new FileDraft("src/a.cpp", "x")))).hasSize(1);
        var kept = List.of(new FileDraft("", "x"), new FileDraft("src/a.cpp", "x")).stream().filter(f -> f.path() != null && !f.path().isBlank()).toList();
        assertThat(kept).hasSize(1);
    }

    private static Violation hiddenCase(String stage, String quote) {
        return new Violation("M2", quote, "hiddenCase:required_6", "사례를 바꾸거나 뺀다", stage);
    }

    @Test
    @DisplayName("shuttle: 필수 사례 hiddenCase 위반은 설계도부터가 아니라 CASES 단계로 돌린다")
    void hiddenCaseRoutesToCases() {
        var result = DevOutputRunService.filterBacking(List.of(hiddenCase("BLUEPRINT", "같은 날짜 중복 행이라 합산과 마지막 값이 갈린다")), n -> false, n -> true);
        assertThat(result.kept()).hasSize(1);
        assertThat(result.kept().getFirst().stage()).isEqualTo("CASES");
        assertThat(TaskReviewService.describe(result.kept())).contains("[단계:CASES]");
        assertThat(StageRouteService.markedStages(TaskReviewService.describe(result.kept()))).containsExactly(TaskPipelineService.Stage.CASES);
    }

    @Test
    @DisplayName("검수자의 다른 풀이가 그 사례에서 정답과 같은 출력이면 오탐이라 버린다")
    void hiddenCaseDroppedWhenAltAgrees() {
        var result = DevOutputRunService.filterBacking(List.of(hiddenCase("BLUEPRINT", "합산과 마지막 값이 갈린다")), n -> false, n -> false);
        assertThat(result.kept()).isEmpty();
        assertThat(result.dropped()).hasSize(1);
    }

    @Test
    @DisplayName("'두 규칙이 같다' 주장은 CASES 로 바꾸지 않고 설계도 단계를 그대로 둔다")
    void sameClaimKeepsBlueprint() {
        var result = DevOutputRunService.filterBacking(List.of(hiddenCase("BLUEPRINT", "건별 버림과 합산 버림이 같은 값이라 구별할 수 없다")), n -> false, n -> true);
        assertThat(result.kept().getFirst().stage()).isEqualTo("BLUEPRINT");
    }

    @Test
    @DisplayName("souvenir: 자료가 17:00 직전 값 16:59 를 말하는데 필수 사례가 안 쓰면 사례를 다시 쓰게 한다")
    void priorValueRequired() {
        String text = "16:59 접수는 당일, 17:00 접수는 다음 날 출고";
        var cases = List.of(new OutputCaseDto("required_1", "", true, "17:00 접수", "RECEIVE 2026-10-19 17:00", "2026-10-20"),
                new OutputCaseDto("required_2", "", false, "16:30 접수", "RECEIVE 2026-10-19 16:30", "2026-10-19"));
        assertThat(OutputCaseService.priorValueProblems(cases, Set.of("17:00"), text)).containsKey("required_1");
        var withPrior = List.of(cases.get(0), new OutputCaseDto("required_2", "", false, "16:59 접수", "RECEIVE 2026-10-19 16:59", "2026-10-19"));
        assertThat(OutputCaseService.priorValueProblems(withPrior, Set.of("17:00"), text)).isEmpty();
        assertThat(OutputCaseService.priorValueProblems(cases, Set.of("17:00"), "17:00 접수는 다음 날")).isEmpty();
    }

    private static final String START = "class Ship {\n    java.time.LocalDate date(java.time.LocalDateTime t) {\n        return t.toLocalDate();\n    }\n}\n";
    private static final String SOLUTION = "class Ship {\n    java.time.LocalDate date(java.time.LocalDateTime t) {\n        java.time.LocalDate d = t.toLocalDate();\n"
            + "        return t.getHour() >= 17 ? d.plusDays(1) : d;\n    }\n}\n";

    @Test
    @DisplayName("souvenir: 자료에 요일 말이 있으면 plusDays(1) 을 다음 영업일로 바꾼 변형을 만들고 사례 안내를 한다")
    void weekendSkipMutant() {
        List<FileDraft> start = List.of(new FileDraft("src/Ship.java", START)), solution = List.of(new FileDraft("src/Ship.java", SOLUTION));
        List<Mutant> mutants = BoundaryMutantService.mutants(start, solution, "17시 이상이면 다음 날. 금요일 18시 접수는 24일.");
        Mutant weekend = mutants.stream().filter(BoundaryMutantService::isWeekendSkip).findFirst().orElseThrow();
        assertThat(weekend.after()).contains("d.plusDays(d.getDayOfWeek().getValue() == 5 ? 3 : d.getDayOfWeek().getValue() == 6 ? 2 : 1)");
        assertThat(BoundaryMutantService.feedback(List.of(weekend))).contains("금요일");
        assertThat(BoundaryMutantService.mutants(start, solution, "17시 이상이면 다음 날.")).noneMatch(BoundaryMutantService::isWeekendSkip);
    }

    @Test
    @DisplayName("welfare: '가 제안', '선택 결과 나' 같은 한 글자 이름을 어색한 ID 로 본다. 일반 낱말은 아니다")
    void oneLetterNames() {
        assertThat(OutputQualityService.badIdsInText("가 제안은 쿠폰 먼저, 나 제안은 회원 할인 먼저")).contains("가 제안은", "나 제안은");
        assertThat(OutputQualityService.badIdsInText("선택 결과 나\n")).contains("결과 나");
        assertThat(OutputQualityService.badIdsInText("제안 가능한 방식이고 나는 결과 다음 주에 본다")).isEmpty();
    }

    @Test
    @DisplayName("recycling: 0원을 영원이라 쓴 말을 0원으로 고친다. 영원히는 그대로")
    void foreverZero() {
        assertThat(OutputCaseService.withoutForeverZero("지급액이 영원인 품목은 요약에 뺀다")).isEqualTo("지급액이 0원인 품목은 요약에 뺀다");
        assertThat(OutputCaseService.withoutForeverZero("금액은 영원히 같다")).isEqualTo("금액은 영원히 같다");
    }
}
