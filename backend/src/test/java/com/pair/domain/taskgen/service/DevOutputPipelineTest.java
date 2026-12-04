package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.CaseInputDto;
import com.pair.domain.taskgen.dto.DevCodeDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.DevOutputAnswerDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.entity.GenStep;
import com.pair.domain.taskgen.service.OutputTaskFixtures.FakeRunner;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import com.pair.domain.taskgen.service.TaskPipelineServiceTest.StageAi;
import com.pair.global.config.TaskGenProperties;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 출력 비교형 생성 경로: 가짜 모델·가짜 실행기로 설계도 → 글 → 시작 코드 → 정답 → 사례(입력, 정답 실행으로 기대 출력) → 조립을 확인한다 */
class DevOutputPipelineTest {

    private static final TaskGenProperties PROPS = new TaskGenProperties(null, null, null, null, null);

    private static StageAi ai(CaseInputDto... caseReplies) {
        StageAi ai = new StageAi().add(DevOutputBlueprintDto.class, OutputTaskFixtures.blueprint()).add(DevWritingDto.class, OutputTaskFixtures.writing())
                .add(DevCodeDto.class, OutputTaskFixtures.code()).add(DevOutputAnswerDto.class, OutputTaskFixtures.answer());
        for (CaseInputDto c : caseReplies) ai.add(CaseInputDto.class, c);
        return ai;
    }

    private static TaskPipelineService.Run<DevDraftDto> run(StageAi ai, FakeRunner runner) {
        return new DevPipelineService(ai, PROPS, true, runner, new OutputMainService()).start(OutputTaskFixtures.FORM);
    }

    private static GenCheckResultDto check(TaskPipelineService.Run<DevDraftDto> run, String name) {
        return run.checks().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
    }

    private static List<String> paths(List<FileDraft> files) {
        return files.stream().map(FileDraft::path).toList();
    }

    private static String content(List<FileDraft> files, String path) {
        return files.stream().filter(f -> f.path().equals(path)).map(FileDraft::content).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("좋은 예 설계도는 출력 비교형 설계도 검사를 통과한다(프롬프트 예와 검사가 맞물림)")
    void exampleBlueprintPassesChecks() {
        DevOutputBlueprintDto o = OutputTaskFixtures.blueprint();
        var b = BlueprintService.normalized(o.toBlueprint(), false);

        assertThat(OutputCaseService.blueprintProblems(o, b, 20)).isEmpty();
        assertThat(b.cases()).extracting(c -> c.name()).noneMatch(n -> n.startsWith("sample_"));
        assertThat(b.examples()).isEmpty();
    }

    @Test
    @DisplayName("새 경로 전체: 클래스, 읽기 전용 Main, 공개 사례, 빈 my_1.in 은 보이고 숨은 사례는 cases/ 그대로, 테스트 파일은 없다")
    void createsOutputTask() {
        FakeRunner runner = new FakeRunner();
        StageAi ai = ai(OutputTaskFixtures.caseInputs(Map.of()));
        List<GenStepDto> steps = new ArrayList<>();

        DevDraftDto d = run(ai, runner).create(steps::add);

        assertThat(steps).extracting(GenStepDto::key).containsSubsequence(GenStep.BLUEPRINT, GenStep.WRITING, GenStep.CODE, GenStep.ANSWER, GenStep.CASES);
        assertThat(d.outputTask()).isTrue();
        assertThat(paths(d.files())).containsExactly("src/order/OrderCheckout.java", "src/order/RewardPolicy.java", "issues/ISSUE-142.md", "docs/meeting-0612.md", "docs/reward-policy-2025.md", "src/Main.java",
                "cases/sample_1.in", "cases/sample_1.out", "cases/sample_2.in", "cases/sample_2.out", "cases/my_1.in");
        assertThat(content(d.files(), "src/Main.java")).isEqualTo(new OutputMainService().javaMain(d.commandList()));
        assertThat(content(d.files(), "cases/sample_1.out")).isEqualTo("200\n19500\n");
        assertThat(content(d.files(), "cases/my_1.in")).isEmpty();
        assertThat(paths(d.hiddenTests())).hasSize(12).allMatch(p -> p.startsWith("cases/required_") || p.startsWith("cases/optional_"));
        assertThat(content(d.hiddenTests(), "cases/required_1.out")).isEqualTo("230\n");
        assertThat(content(d.hiddenTests(), "cases/required_2.out")).isEqualTo("190\n");
        assertThat(d.files().stream().map(FileDraft::path)).noneMatch(p -> p.startsWith("test/"));
        assertThat(d.solution()).extracting(FileDraft::path).containsExactly("src/order/OrderCheckout.java", "src/order/RewardPolicy.java");
        assertThat(d.cases()).hasSize(8).allMatch(c -> c.expected() != null && c.input() != null);
        assertThat(d.cases()).filteredOn(OutputCaseDto::sample).noneMatch(OutputCaseDto::targetsFlaw);
    }

    @Test
    @DisplayName("요구사항 끝에 코드가 입출력 형식과 공개 예시를 붙이고, 숨은 사례 입력은 글에 없다")
    void requirementsCarryFormatAndSamplesOnly() {
        DevDraftDto d = run(ai(OutputTaskFixtures.caseInputs(Map.of())), new FakeRunner()).create(s -> {});
        String req = String.join("\n", d.requirements());

        assertThat(d.requirements().getFirst()).startsWith("만들 기능:");
        assertThat(req).contains("입력 형식:", "출력 형식:", "`ADD name price quantity`", "`PAYABLE usedPoints`", "공개 예시 1", "`PAYABLE 500`", "`19500`");
        assertThat(req).doesNotContain("23456", "15550", "엽서");
        assertThat(String.join("\n", d.description())).doesNotContain("23456");
    }

    @Test
    @DisplayName("실행기에는 Main, 정답 클래스, 입력만 보내고 기대 출력(.out)은 보내지 않는다. 시작 코드 컴파일 확인(CODE 직후) 1번 + 정답 실행 2번(재현성) + 시작 코드 컴파일 1번")
    void runnerGetsInputsOnly() {
        FakeRunner runner = new FakeRunner();
        run(ai(OutputTaskFixtures.caseInputs(Map.of())), runner).create(s -> {});

        assertThat(runner.calls).hasSize(4);
        assertThat(runner.calls.getFirst()).containsEntry("src/order/RewardPolicy.java", OutputTaskFixtures.POLICY); // CODE 직후 컴파일 확인도 정답 없이
        Map<String, String> first = runner.calls.get(1);
        assertThat(first).containsKey("src/Main.java").containsEntry("src/order/RewardPolicy.java", OutputTaskFixtures.POLICY_FIXED);
        assertThat(first.keySet()).noneMatch(p -> p.endsWith(".out") || p.startsWith("test/"));
        assertThat(first.keySet().stream().filter(p -> p.startsWith("cases/"))).hasSize(8);
        assertThat(runner.calls.getLast()).containsEntry("src/order/RewardPolicy.java", OutputTaskFixtures.POLICY); // 시작 코드 컴파일은 정답 없이
    }

    @Test
    @DisplayName("읽히지 않는 입력은 그 사례만 이유와 함께 다시 쓰게 한다")
    void rewritesOnlyBadCase() {
        StageAi ai = ai(OutputTaskFixtures.caseInputs(Map.of("sample_2", "ADD 펜 3,000원 1\nPAYABLE 0", "required_2", "ADD 모자 15550 1")),
                new CaseInputDto(List.of(new CaseInputDto.Item("sample_2", OutputTaskFixtures.INPUTS.get("sample_2")),
                        new CaseInputDto.Item("required_2", OutputTaskFixtures.INPUTS.get("required_2")))));
        var run = run(ai, new FakeRunner());

        DevDraftDto d = run.create(s -> {});

        assertThat(ai.order.stream().filter(t -> t == CaseInputDto.class)).hasSize(2);
        String retry = ai.users.get(ai.order.lastIndexOf(CaseInputDto.class));
        assertThat(retry).contains("sample_2", "INT 모양이 아닙니다", "required_2", "조회 명령이 없어").doesNotContain("required_1:");
        assertThat(content(d.files(), "cases/sample_2.out")).isEqualTo("9000\n");
        assertThat(check(run, OutputCaseService.CASE_INPUT_CHECK).ok()).isTrue();
        assertThat(check(run, OutputCaseService.PLAN_CHECK).ok()).isTrue();
    }

    @Test
    @DisplayName("공개 예시가 정답에서 ERROR 를 내면 다시 쓰게 하고, 끝내 남으면 사례 단계로 돌린다")
    void sampleErrorIsRewrittenThenRouted() {
        CaseInputDto bad = OutputTaskFixtures.caseInputs(Map.of("sample_1", "ADD 노트 10000 2\nADD 노트 -5 0\nPOINTS"));
        StageAi ai = ai(bad);
        FakeRunner runner = new FakeRunner() {
            @Override
            public synchronized RunResult run(Map<String, String> sources) {
                RunResult r = super.run(sources);
                return new RunResult(r.compiled(), r.lines(), r.passed(), r.failed(), r.tests().stream()
                        .map(t -> t.name().equals("sample_1") ? new TestCase(t.name(), true, "ERROR\n200\n", 0, "") : t).toList(), r.diagnostics(), r.millis());
            }
        };
        var run = run(ai, runner);
        run.create(s -> {});

        assertThat(ai.order.stream().filter(t -> t == CaseInputDto.class)).hasSize(1 + DevOutputRunService.CASE_REWRITES);
        GenCheckResultDto c = check(run, OutputCaseService.CASE_INPUT_CHECK);
        assertThat(c.ok()).isFalse();
        assertThat(c.detail()).contains("sample_1", "ERROR");
        assertThat(DevOutputRunService.owners(c, List.of())).containsExactly(Stage.CASES);
    }

    @Test
    @DisplayName("두 번 돌린 출력이 다르면 재현성 실패, 정답 쪽으로 돌린다")
    void flakyOutputFails() {
        FakeRunner runner = new FakeRunner();
        runner.flaky = true;
        var run = run(ai(OutputTaskFixtures.caseInputs(Map.of())), runner);
        run.create(s -> {});

        GenCheckResultDto c = check(run, OutputCaseService.REPRO_CHECK);
        assertThat(c.ok()).isFalse();
        assertThat(DevOutputRunService.owners(c, List.of())).containsExactly(Stage.ANSWER, Stage.CASES);
    }

    @Test
    @DisplayName("정답이 Main 과 컴파일되지 않으면 기대 출력을 못 만들어 실패하고, 저장할 파일은 빈 글로 남는다")
    void compileFailure() {
        FakeRunner runner = new FakeRunner();
        runner.compileFails = true;
        var run = run(ai(OutputTaskFixtures.caseInputs(Map.of())), runner);
        DevDraftDto d = run.create(s -> {});

        assertThat(check(run, OutputCaseService.ANSWER_RUN_CHECK).ok()).isFalse();
        assertThat(check(run, OutputCaseService.START_COMPILE_CHECK).ok()).isFalse();
        assertThat(content(d.files(), "cases/sample_1.out")).isEmpty();
        assertThat(d.files()).allMatch(f -> f.content() != null);
    }

    @Test
    @DisplayName("정답 쪽을 다시 만들면 사례 입력은 그대로 두고 기대 출력만 다시 만든다")
    void answerRedoKeepsInputs() {
        StageAi ai = ai(OutputTaskFixtures.caseInputs(Map.of()));
        FakeRunner runner = new FakeRunner();
        var run = run(ai, runner);
        run.create(s -> {});
        int before = runner.calls.size();
        List<GenStepDto> steps = new ArrayList<>();

        run.redo(List.of(new GenCheckResultDto(OutputCaseService.REPRO_CHECK, false, "다름")), steps::add);

        assertThat(run.redone()).contains("ANSWER", "CASES").doesNotContain("BLUEPRINT");
        assertThat(steps).extracting(GenStepDto::key).contains(GenStep.ANSWER, GenStep.CASES);
        assertThat(ai.order.stream().filter(t -> t == CaseInputDto.class)).hasSize(1);
        assertThat(runner.calls.size()).isGreaterThan(before);
    }

    @Test
    @DisplayName("출력 비교형 검사 이름은 제 단계로, 그 밖은 테스트형 규칙으로 간다")
    void ownersOfOutputChecks() {
        assertThat(DevOutputRunService.owners(new GenCheckResultDto(OutputCaseService.START_COMPILE_CHECK, false, "x"), List.of())).isEqualTo(EnumSet.of(Stage.CODE, Stage.CASES));
        assertThat(DevOutputRunService.owners(new GenCheckResultDto(OutputCaseService.ANSWER_RUN_CHECK, false, "x"), List.of())).isEqualTo(EnumSet.of(Stage.ANSWER, Stage.CASES));
        assertThat(DevOutputRunService.owners(new GenCheckResultDto(TaskPipelineService.BLUEPRINT_CHECK, false, "x"), List.of())).isEqualTo(EnumSet.of(Stage.BLUEPRINT));
    }

    @Test
    @DisplayName("설정이 꺼져 있으면 테스트형 Run 과 기존 진행 단계 계획 그대로, 켜면 사례 단계가 더해지고 단독 풀이·번역도 돈다")
    void offKeepsTestTypePath() {
        var off = new DevPipelineService(ai(), PROPS);
        assertThat(off.outputMode()).isFalse();
        assertThat(off.start(OutputTaskFixtures.FORM)).isNotInstanceOf(DevOutputRunService.class);
        assertThat(GenStep.plan("DEV", false)).isEqualTo(GenStep.plan("DEV")).doesNotContain(GenStep.CASES).contains(GenStep.SOLO, GenStep.TRANSLATE);
        assertThat(GenStep.plan("DEV", true)).containsSubsequence(GenStep.ANSWER, GenStep.CASES, GenStep.GATE, GenStep.SOLO, GenStep.TRANSLATE, GenStep.SAVE);
        assertThat(GenStep.plan("BIZ", true)).isEqualTo(GenStep.plan("BIZ"));
    }
}
