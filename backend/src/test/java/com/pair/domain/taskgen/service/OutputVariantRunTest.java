package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.CaseInputDto;
import com.pair.domain.taskgen.dto.DevCodeDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevOutputAnswerDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.LanguageVariantDto;
import com.pair.domain.taskgen.service.OutputLanguageVariantTest.FakeOutputTranslator;
import com.pair.domain.taskgen.service.TaskPipelineServiceTest.StageAi;
import com.pair.global.config.PairProperties;
import com.pair.global.config.TaskGenProperties;
import com.pair.global.config.TaskGenTranslateProperties;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.SandboxRunner;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

/**
 * 출력 비교형 실행 검사와 세 언어 번역(M8)을 Docker 샌드박스에서 실제로 돌린다: Java 원본 검사, Python·C++ 번역 클래스가 생성 Main 과 함께
 * 컴파일되고 같은 입력에서 Java 와 같은 출력을 낸다. 모델은 가짜. Docker 가 없으면 건너뛴다
 */
@Tag("slow")
@EnabledIf("com.pair.infra.sandbox.SandboxRunnerTest#dockerReady")
class OutputVariantRunTest {

    private final CodeRunner runner = new SandboxRunner(new PairProperties(null, null, null, null, new PairProperties.Run(120), null, null));

    private DevDraftDto javaTask() {
        StageAi ai = new StageAi().add(DevOutputBlueprintDto.class, OutputTaskFixtures.blueprint()).add(DevWritingDto.class, OutputTaskFixtures.writing())
                .add(DevCodeDto.class, OutputTaskFixtures.code()).add(DevOutputAnswerDto.class, OutputTaskFixtures.answer())
                .add(CaseInputDto.class, OutputTaskFixtures.caseInputs(Map.of()));
        return new DevPipelineService(ai, new TaskGenProperties(null, null, null, null, null), true, runner, new OutputMainService()).start(OutputTaskFixtures.FORM).create(s -> {});
    }

    @Test
    void javaChecksAndBothTranslationsPassInTheSandbox() {
        DevDraftDto java = javaTask();
        List<GenCheckResultDto> checks = OutputCheckService.checks(runner, java).stream().map(c -> c.run(java)).toList();
        assertThat(checks).allMatch(GenCheckResultDto::ok, "Java 실행 검사: " + checks);

        TaskGenTranslateProperties cfg = new TaskGenTranslateProperties("test-model", "low", 2000, 0, true);
        FakeOutputTranslator ai = new FakeOutputTranslator().reply("Python", OutputVariantFixtures.python()).reply("C++", OutputVariantFixtures.cpp());
        var o = new LanguageVariantService(new TranslationService(ai, cfg), new TaskGenRunService(runner, runner, 2), cfg).generate(OutputTaskFixtures.FORM, java, s -> {});

        for (LanguageVariantDto v : o.variants()) assertThat(v.passed()).as(v.language() + " " + v.problems()).isTrue();
    }

    @Test
    void translationThatFixesTheFlawInTheStarterFailsM8() {
        DevDraftDto java = javaTask();
        var good = OutputVariantFixtures.python();
        var flawFixed = new com.pair.domain.taskgen.dto.OutputTranslationDto(List.of(good.files().get(0),
                new com.pair.domain.taskgen.dto.DevDraftDto.FileDraft("src/order/reward_policy.py", OutputVariantFixtures.PY_POLICY_FIXED)), good.solution(), good.altSolutions(), good.wrongFixes());
        TaskGenTranslateProperties cfg = new TaskGenTranslateProperties("test-model", "low", 2000, 0, true);
        FakeOutputTranslator ai = new FakeOutputTranslator().reply("Python", flawFixed).reply("C++", OutputVariantFixtures.cpp());
        var o = new LanguageVariantService(new TranslationService(ai, cfg), new TaskGenRunService(runner, runner, 2), cfg).generate(OutputTaskFixtures.FORM, java, s -> {});

        LanguageVariantDto py = o.variants().stream().filter(v -> v.language().equals("PYTHON")).findFirst().orElseThrow();
        assertThat(py.passed()).isFalse();
        assertThat(String.join(" ", py.problems())).contains(EquivalenceCheckService.OUT_START);
    }
}
