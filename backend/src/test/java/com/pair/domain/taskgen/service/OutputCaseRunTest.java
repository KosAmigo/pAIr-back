package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.CaseInputDto;
import com.pair.domain.taskgen.dto.DevCodeDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevOutputAnswerDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.service.TaskPipelineServiceTest.StageAi;
import com.pair.global.config.PairProperties;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.SandboxRunner;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

/** 출력 비교형 생성의 기대 출력 만들기를 Docker 샌드박스(pair-sandbox 이미지)에서 실제로 돌린다. 모델은 가짜. Docker 가 없으면 건너뛴다 */
@Tag("slow")
@EnabledIf("com.pair.infra.sandbox.SandboxRunnerTest#dockerReady")
class OutputCaseRunTest {

    private final CodeRunner runner = new SandboxRunner(new PairProperties(null, null, null, null, new PairProperties.Run(120), null, null));

    private static List<OutputCaseDto> cases() {
        return OutputTaskFixtures.INPUTS.entrySet().stream().map(e -> new OutputCaseDto(e.getKey(), "", false, "", e.getValue(), null)).toList();
    }

    @Test
    void solutionAndStarterOutputs() {
        var list = OutputCaseService.normalized(OutputTaskFixtures.blueprint().commandList());
        String main = new OutputMainService().javaMain(list);
        var code = OutputTaskFixtures.code().files().subList(0, 2);

        OutputCaseService.Outputs solved = OutputCaseService.run(runner, code, OutputTaskFixtures.answer().solution(), main, cases());
        OutputCaseService.Outputs start = OutputCaseService.run(runner, code, List.of(), main, cases());

        assertThat(solved.compiled()).isTrue();
        assertThat(solved.outputs()).containsEntry("sample_1", "200\n19500").containsEntry("required_settlement_1", "230")
                .containsEntry("required_mixed_1", "190").containsEntry("required_payable_2", "23300").containsEntry("optional_small_item_1", "0");
        assertThat(start.outputs()).containsEntry("sample_1", "200\nERROR").containsEntry("required_settlement_1", "235").containsEntry("optional_small_item_1", "9");
    }

    @Test
    void pipelineMakesExpectedOutputsByRunningTheSolution() {
        StageAi ai = new StageAi().add(DevOutputBlueprintDto.class, OutputTaskFixtures.blueprint()).add(DevWritingDto.class, OutputTaskFixtures.writing())
                .add(DevCodeDto.class, OutputTaskFixtures.code()).add(DevOutputAnswerDto.class, OutputTaskFixtures.answer())
                .add(CaseInputDto.class, OutputTaskFixtures.caseInputs(Map.of()));
        var run = new DevPipelineService(ai, new TaskGenProperties(null, null, null, null, null), true, runner, new OutputMainService()).start(OutputTaskFixtures.FORM);

        DevDraftDto d = run.create(s -> {});

        assertThat(d.cases()).extracting(c -> c.name() + "=" + c.expected()).contains("sample_2=9000\n", "required_payable_1=19840\n", "optional_full_points_1=0\n");
        assertThat(run.checks()).filteredOn(c -> c.name().equals(OutputCaseService.REPRO_CHECK) || c.name().equals(OutputCaseService.START_COMPILE_CHECK)
                || c.name().equals(OutputCaseService.CASE_INPUT_CHECK) || c.name().equals(OutputCaseService.PLAN_CHECK)).hasSize(4).allMatch(GenCheckResultDto::ok);
    }
}
