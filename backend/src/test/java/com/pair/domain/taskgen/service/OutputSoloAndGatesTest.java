package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.service.OutputTaskFixtures.FakeRunner;
import com.pair.global.config.TaskGenProperties;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 출력 비교형 AI 단독 풀이 판정, 검수자 다른 풀이 실행, 품질 게이트 입력·프롬프트(가짜 실행기) */
class OutputSoloAndGatesTest {

    private final FakeRunner runner = new FakeRunner();
    private final DevDraftDto d = OutputCheckServiceTest.draft(runner);
    private final SoloSolveService solo = new SoloSolveService(null, new TaskGenProperties(null, null, null, null, null), null, runner);

    private static Map<String, String> files(String... pathContent) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < pathContent.length; i += 2) m.put(pathContent[i], pathContent[i + 1]);
        return m;
    }

    @Test
    @DisplayName("단독 풀이: 숨은 필수 사례를 모두 맞히면 풂, 결함 사례가 다르면 놓침, 공개 예시를 깨거나 컴파일 안 되면 무효")
    void soloOutcome() {
        var solved = solo.outputOutcome(d, files("src/order/OrderCheckout.java", OutputTaskFixtures.CHECKOUT_FIXED, "src/order/RewardPolicy.java", OutputTaskFixtures.POLICY_FIXED));
        assertThat(solved.solved()).isTrue();

        var missed = solo.outputOutcome(d, files("src/order/OrderCheckout.java", OutputTaskFixtures.CHECKOUT_FIXED));
        assertThat(missed.solved()).isFalse();
        assertThat(missed.invalid()).isNull();

        var brokeSample = solo.outputOutcome(d, files("src/order/RewardPolicy.java", OutputTaskFixtures.POLICY_FIXED));
        assertThat(brokeSample.invalid()).isNotNull();
        assertThat(brokeSample.invalid().reason()).contains("공개 예시가 다름");

        var broken = solo.outputOutcome(d, files("src/order/OrderCheckout.java", "COMPILE_ERROR"));
        assertThat(broken.invalid().reason()).contains("컴파일되지 않음");
    }

    @Test
    @DisplayName("단독 풀이 질문은 Main 은 읽기 전용이고 공개 예시로 확인하라고 하며, 붙일 파일에 공개 예시와 my_1.in 이 있다")
    void soloPromptForOutputTask() {
        String prompt = SoloSolveService.prompt(d);
        assertThat(prompt).contains(SoloSolveService.OUTPUT_REQUEST, "[파일 cases/sample_1.in]", "[파일 cases/my_1.in]", "[파일 src/Main.java]")
                .doesNotContain("공개 테스트", "required_1");
    }

    @Test
    @DisplayName("품질 게이트 입력: 출력 비교형 머리, 사례 입력과 기대 출력(테스트 본문 없음), 출력 비교형 프롬프트를 고른다")
    void gateInputs() {
        var bp = BlueprintService.normalized(OutputTaskFixtures.blueprint().toBlueprint(), false);
        String backing = TaskReviewService.devInput(TaskReviewService.Check.BACKING, OutputTaskFixtures.FORM, bp, d);
        assertThat(backing).startsWith(TaskReviewService.OUTPUT_MODE).contains(TaskReviewService.OUTPUT_CASES_MARK, "사례 required_1", "[입력]\nADD 가방 23456 1", "[기대 출력]\n230")
                .doesNotContain("테스트 본문", TaskReviewService.CASES_MARK);
        String alt = TaskReviewService.devInput(TaskReviewService.Check.ALT, OutputTaskFixtures.FORM, bp, d);
        assertThat(alt).startsWith(TaskReviewService.OUTPUT_MODE).contains("[숨은 사례(입력과 기대 출력)]", "[공식 정답 풀이 src/order/RewardPolicy.java]");
        assertThat(TaskReviewService.devInput(TaskReviewService.Check.LEAK, OutputTaskFixtures.FORM, bp, d)).startsWith(TaskReviewService.OUTPUT_MODE).contains("[보이는 파일 cases/sample_1.in]");

        for (var c : List.of(TaskReviewService.Check.LEAK, TaskReviewService.Check.BACKING, TaskReviewService.Check.ALT, TaskReviewService.Check.BLUEPRINT)) {
            String prompt = TaskPromptService.check(TaskReviewService.outputResource(c));
            assertThat(prompt).as(c.name()).isNotBlank().doesNotContain("숨은 테스트", "공개 테스트");
        }
        assertThat(TaskReviewService.outputResource(TaskReviewService.Check.CONSISTENCY)).isEqualTo(TaskReviewService.Check.CONSISTENCY.resource);
    }

    @Test
    @DisplayName("근거 점검 입력: 사례 단계 끝에서 고른 근거를 쓰고, 설계도의 계획 기대 결과는 보이지 않는다")
    void backingInputUsesChosenBasis() {
        var bp = BlueprintService.normalized(OutputTaskFixtures.blueprint().toBlueprint(), false);
        String planned = bp.cases().getFirst().basis();
        var chosen = OutputBasisService.withBasis(d.cases(), java.util.Map.of("required_1", "고른 근거 문장 하나"));
        String backing = TaskReviewService.devInput(TaskReviewService.Check.BACKING, OutputTaskFixtures.FORM, bp, d.withOutput(d.commandList(), chosen, d.files(), d.hiddenTests()));
        assertThat(backing).contains("사례 required_1 | 근거 문장: 고른 근거 문장 하나").doesNotContain("계획한 기대 결과");
        assertThat(planned).isNotEqualTo("고른 근거 문장 하나");
    }

    @Test
    @DisplayName("검수자 다른 풀이: 결함 사례에서만 다르면 위반 아님, 다른 숨은 사례에서 다르면 M2 위반(사례 입력과 출력)")
    void reviewerAltRun() {
        var gen = new DevTaskGeneratorService(null, new TaskGenProperties(null, null, null, null, null), runner, null, null);

        var flawOnly = gen.altRun(d, List.of(new FileDraft("src/order/OrderCheckout.java", OutputTaskFixtures.CHECKOUT_FIXED)));
        assertThat(flawOnly.violations()).isEmpty();
        assertThat(flawOnly.notes()).containsKey("altSolutionIgnored");

        // 공개 예시를 뺀 과제에서 결제액을 안 만든 풀이: 결함과 상관없는 숨은 사례(required_payable_…)만 다르다
        DevDraftDto noSamples = d.withOutputFields(d.commandList(), d.cases().stream().filter(c -> !c.sample()).toList());
        var strict = gen.altRun(noSamples, List.of(new FileDraft("src/order/RewardPolicy.java", OutputTaskFixtures.POLICY_FIXED)));
        assertThat(strict.violations()).singleElement().satisfies(v -> {
            assertThat(v.item()).isEqualTo("M2");
            assertThat(v.quote()).contains("required_3", "기대 출력 `19840`", "검수자 풀이 출력 `ERROR`");
        });
    }
}
