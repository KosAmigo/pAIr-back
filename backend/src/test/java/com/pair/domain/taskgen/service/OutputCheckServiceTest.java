package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.DevCodeDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.DevOutputAnswerDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.CaseInputDto;
import com.pair.domain.taskgen.service.OutputTaskFixtures.FakeRunner;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import com.pair.domain.taskgen.service.TaskPipelineServiceTest.StageAi;
import com.pair.global.config.TaskGenProperties;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 출력 비교형 실행 검사(규칙 문서 6절 대응표): 가짜 모델로 만든 과제를 가짜 실행기로 검사한다 */
class OutputCheckServiceTest {

    private final FakeRunner runner = new FakeRunner();

    static DevDraftDto draft(FakeRunner runner, DevCodeDto code, DevOutputAnswerDto answer) {
        StageAi ai = new StageAi().add(DevOutputBlueprintDto.class, OutputTaskFixtures.blueprint()).add(DevWritingDto.class, OutputTaskFixtures.writing())
                .add(DevCodeDto.class, code).add(DevOutputAnswerDto.class, answer).add(CaseInputDto.class, OutputTaskFixtures.caseInputs(Map.of()));
        return new DevPipelineService(ai, new TaskGenProperties(null, null, null, null, null), true, runner, new OutputMainService()).start(OutputTaskFixtures.FORM).create(s -> {});
    }

    static DevDraftDto draft(FakeRunner runner) {
        return draft(runner, OutputTaskFixtures.code(), OutputTaskFixtures.answer());
    }

    private List<GenCheckResultDto> run(DevDraftDto d) {
        return OutputCheckService.checks(runner, d).stream().map(c -> c.run(d)).toList();
    }

    private static GenCheckResultDto of(List<GenCheckResultDto> results, String name) {
        return results.stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow();
    }

    private static DevOutputAnswerDto answerWith(List<DevDraftDto.AltSolution> alts, List<DevDraftDto.WrongFix> wrongs) {
        DevOutputAnswerDto a = OutputTaskFixtures.answer();
        return new DevOutputAnswerDto(a.answer(), a.solution(), alts, wrongs);
    }

    @Test
    @DisplayName("좋은 과제는 출력 비교형 실행 검사를 모두 통과하고, 테스트형 대기 경고는 없다")
    void goodTaskPassesAll() {
        DevDraftDto d = draft(runner);
        List<GenCheckResultDto> results = run(d);

        assertThat(results).extracting(GenCheckResultDto::name).containsExactly(OutputCheckService.START_SAMPLE, OutputCheckService.START_FLAW, OutputCheckService.SOLVED,
                OutputCheckService.WRONG, OutputCheckService.ALT, OutputCheckService.FAKE, OutputCheckService.FLAW_CASES, OutputCheckService.TIME);
        assertThat(results).allMatch(GenCheckResultDto::ok, "모두 통과: " + results);
        assertThat(of(results, OutputCheckService.START_SAMPLE).detail()).contains("새 명령의 줄은 ERROR");
        assertThat(DevCheckService.forOutputDraft(runner, d, OutputTaskFixtures.FORM)).extracting(GenCheckService::name)
                .contains(DevCheckService.NO_HINT, DevCheckService.AMOUNT, OutputCheckService.SOLVED).doesNotContain(DevCheckService.START_PASSES, DevCheckService.HIDDEN_CATCHES);
    }

    @Test
    @DisplayName("결함이 없는 시작 코드는 결함 사례에서 같아 실패하고, 시작 코드 단계로 돌아간다")
    void flawMustShowInStarter() {
        DevCodeDto fixedStart = new DevCodeDto(List.of(new FileDraft("src/order/OrderCheckout.java", OutputTaskFixtures.CHECKOUT),
                new FileDraft("src/order/RewardPolicy.java", OutputTaskFixtures.POLICY_FIXED)));
        GenCheckResultDto r = of(run(draft(runner, fixedStart, OutputTaskFixtures.answer())), OutputCheckService.START_FLAW);

        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("required_1", "시작 코드에서도 기대 출력과 같습니다", "`ADD 가방 23456 1`");
        assertThat(DevOutputRunService.owners(r, List.of())).isEqualTo(EnumSet.of(Stage.CODE, Stage.CASES));
    }

    @Test
    @DisplayName("오답이 숨은 필수 사례를 모두 맞히면 실패, 공개 예시까지 틀리면 경고")
    void wrongFixesMustMissRequired() {
        List<DevDraftDto.WrongFix> sameAsSolution = List.of(new DevDraftDto.WrongFix("정답과 같은 풀이", OutputTaskFixtures.answer().solution()),
                OutputTaskFixtures.answer().wrongFixes().getFirst());
        GenCheckResultDto bad = of(run(draft(runner, OutputTaskFixtures.code(), answerWith(OutputTaskFixtures.answer().altSolutions(), sameAsSolution))), OutputCheckService.WRONG);
        assertThat(bad.ok()).isFalse();
        assertThat(bad.detail()).contains("오답 1", "숨은 필수 사례를 모두 맞힙니다");

        List<DevDraftDto.WrongFix> weak = List.of(new DevDraftDto.WrongFix("결제액을 안 만든다", List.of(new FileDraft("src/order/RewardPolicy.java", OutputTaskFixtures.POLICY))),
                OutputTaskFixtures.answer().wrongFixes().getFirst());
        GenCheckResultDto warn = of(run(draft(runner, OutputTaskFixtures.code(), answerWith(OutputTaskFixtures.answer().altSolutions(), weak))), OutputCheckService.WRONG);
        assertThat(warn.needsRegeneration()).as(warn.detail()).isFalse();
        assertThat(warn.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(warn.detail()).contains("공개 예시");
    }

    @Test
    @DisplayName("다른 풀이가 사례 하나라도 다르면 실패하고 사례 입력과 출력을 알려 준다(M2)")
    void altMustMatchEveryCase() {
        List<DevDraftDto.AltSolution> wrongAlt = List.of(new DevDraftDto.AltSolution("합계에서 반올림", List.of(new FileDraft("src/order/OrderCheckout.java", OutputTaskFixtures.CHECKOUT_FIXED))));
        GenCheckResultDto r = of(run(draft(runner, OutputTaskFixtures.code(), answerWith(wrongAlt, OutputTaskFixtures.answer().wrongFixes()))), OutputCheckService.ALT);

        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("다른 풀이 1", "required_1", "기대 출력 `230`", "이 풀이 출력 `235`");
    }

    @Test
    @DisplayName("공개 예시 줄 맞추기: 기존 조회 줄이 다르면 실패, 새 바꾸는 명령은 ERROR 뒤 비교를 멈춘다")
    void alignSampleLines() {
        var list = OutputCaseService.normalized(OutputTaskFixtures.blueprint().commandList());
        Set<String> added = Set.of("PAYABLE");

        assertThat(OutputCheckService.align(list, added, "ADD 노트 10000 2\nPOINTS\nPAYABLE 500", "200\n19500", "200\nERROR").problem()).isNull();
        assertThat(OutputCheckService.align(list, added, "ADD 노트 10000 2\nPOINTS", "200", "201").problem()).contains("기대 출력 `200`", "`201`");
        assertThat(OutputCheckService.align(list, added, "ADD 노트 10000 2\nPAYABLE 500", "19500", "19500").problem()).contains("새 명령이라 ERROR");

        var withAction = new com.pair.domain.taskgen.dto.CommandListDto(list.className(), list.javaImport(), null, null, null, null, null, list.constructorArgs(),
                List.of(list.commands().get(0), list.commands().get(1), new com.pair.domain.taskgen.dto.CommandListDto.Command("USE", com.pair.domain.taskgen.dto.CommandListDto.Kind.ACTION,
                        List.of(com.pair.domain.taskgen.dto.CommandListDto.ArgType.INT), "use", null)));
        OutputCheckService.Alignment a = OutputCheckService.align(withAction, Set.of("USE"), "ADD 노트 10000 2\nUSE 100\nPOINTS", "100", "ERROR\n200");
        assertThat(a.problem()).isNull();
        assertThat(a.skipped()).isEqualTo(1);
    }

    @Test
    @DisplayName("추가한 메서드를 상수로 바꿔도 숨은 필수 사례가 모두 같으면 실패(설계도로)")
    void fakeImplementationMustBeCaught() {
        DevDraftDto d = draft(runner);
        // 결제액 사례를 모두 optional 로 바꾼 사례 목록: 상수 가짜를 required 가 못 잡는다
        var cases = d.cases().stream().map(c -> java.util.Set.of("required_3", "required_4").contains(c.name()) ? new com.pair.domain.taskgen.dto.OutputCaseDto(c.name().replace("required_", "optional_"), c.target(),
                c.targetsFlaw(), c.basis(), c.input(), c.expected()) : c).toList();
        DevDraftDto weak = d.withOutputFields(d.commandList(), cases);
        GenCheckResultDto r = OutputCheckService.fake(runner, new OutputRunService(runner, weak));

        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("payable()", "return 0L;");
        assertThat(DevOutputRunService.owners(new GenCheckResultDto(OutputCheckService.FAKE, false, r.detail()), List.of())).contains(Stage.BLUEPRINT);
    }
}
