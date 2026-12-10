package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto.CasePlan;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.ReviewResultDto;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발 생성 설계 점검(12-10) 고치기: 부분 수정 뒤 다시 돌 단계, 임계값 사실 검사, 조기 점검 경고, 같은 실패 올림, 이어 만들기 예산, 캐시 표시 */
class DevDesignFixTest {

    private static final com.pair.global.config.TaskGenProperties PROPS = new com.pair.global.config.TaskGenProperties(null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null, null);

    private static DevOutputBlueprintDto plan(List<BlueprintDto.Fact> facts, List<BlueprintDto.Flaw> flaws, List<CasePlan> cases, List<String> api) {
        return new DevOutputBlueprintDto("t", "s", "c", "기능 구현", List.of(), "상황", api, facts, flaws, List.of(), List.of(), null, cases, List.of("src/A.java"), List.of(), List.of());
    }

    private static BlueprintDto.Fact fact(String text) {
        return new BlueprintDto.Fact(text, "description");
    }

    private static final List<BlueprintDto.Flaw> FLAWS = List.of(new BlueprintDto.Flaw("경계", "A.cut", "17시 접수 건은 다음 날 처리되었다", "required_1", "", "", "", "", ""));

    private static List<CasePlan> cases(String basis) {
        return List.of(new CasePlan("required_1", "17시 접수", "NEXT", basis, true), new CasePlan("required_2", "16시 접수", "TODAY", "16시 접수 건은 당일 처리되었다", false));
    }

    @Test
    @DisplayName("4번: 사실, 사례 근거 문장만 바뀐 부분 수정은 작성과 사례만 다시 돈다")
    void textCellsOnlyNarrowsToWritingAndCases() {
        var before = plan(List.of(fact("접수 마감은 17시이다")), FLAWS, cases("17시 접수 건은 다음 날 처리되었다"), List.of("기존: A.cut(): int"));
        var after = plan(List.of(fact("접수 마감은 17시이다. 17시 접수 건은 다음 날 처리되었다")), FLAWS, cases("17시 접수 건은 다음 영업일 처리되었다"), List.of("기존: A.cut(): int"));
        assertThat(StageRouteService.textCellsOnly(before, after)).isTrue();
        assertThat(StageRouteService.TEXT_CELL_STAGES).containsExactlyInAnyOrder(com.pair.domain.taskgen.service.TaskPipelineService.Stage.WRITING,
                com.pair.domain.taskgen.service.TaskPipelineService.Stage.CASES);
    }

    private static BlueprintDto blueprint(List<BlueprintDto.Fact> facts, String flawWhat, String wrong) {
        var flaw = new BlueprintDto.Flaw(flawWhat, "Policy.cut", "x", "required_1", wrong, "required_2", "", "", "");
        return new BlueprintDto("t", "s", "c", "k", List.of(), "sc", List.of(), facts, null, List.of(flaw), List.of(), List.of(), null, List.of(), List.of(), List.of(), List.of());
    }

    @Test
    @DisplayName("6번: 정각이라는 낱말이 없어도 경계 양쪽 값의 결과가 다른 두 기록이면 통과한다(M2)")
    void recordsOnBothSidesPassWithoutKeywords() {
        var bp = blueprint(List.of(fact("17:00 접수 건은 다음 날 처리되었다"), fact("16:59 접수 건은 당일 처리되었다")), "17시부터 다음 날 처리인데 시작 코드는 접수일 그대로", "17시 초과만 이월");
        assertThat(OutputCaseService.thresholdFactProblems(bp)).isEmpty();
        // 낱말만 있고 숫자가 한쪽뿐인 규칙 문장은 통과하지 못한다
        var ruleOnly = blueprint(List.of(fact("17시 정각부터는 다음 날로 처리한다"), fact("정확히 마감 시각의 접수는 다음 날이다")), "17시부터 다음 날 처리인데 시작 코드는 접수일 그대로", "17시 초과만 이월");
        assertThat(OutputCaseService.thresholdFactProblems(ruleOnly)).hasSize(1);
    }

    @Test
    @DisplayName("6번: 두 값이 경계의 같은 쪽이거나 결과가 같으면 실패하고, 직전을 말하는 문장은 경계 바로 앞 값으로 본다")
    void sameSideOrSameResultFails() {
        String what = "17시부터 다음 날 처리인데 시작 코드는 접수일 그대로";
        assertThat(OutputCaseService.thresholdFactProblems(blueprint(List.of(fact("17:10 접수 건은 다음 날 처리되었다"), fact("17:30 접수 건은 다음 날 처리되었다")), what, "17시 초과만 이월"))).hasSize(1);
        assertThat(OutputCaseService.thresholdFactProblems(blueprint(List.of(fact("16:00 접수 건은 당일 처리되었다"), fact("16:30 접수 건은 당일 처리되었다")), what, "17시 초과만 이월"))).hasSize(1);
        assertThat(OutputCaseService.thresholdFactProblems(blueprint(List.of(fact("17시 접수 건은 다음 날 처리되었다"), fact("17시 직전 접수 건은 당일 처리되었다")), what, "17시 초과만 이월"))).isEmpty();
    }

    @Test
    @DisplayName("6번: 숫자 한계(72시간)도 숫자로 읽고, 시간 단위의 시를 시각으로 읽지 않는다")
    void plainNumberThreshold() {
        String what = "72시간 이상이면 연체인데 시작 코드는 초과만 연체로 본다";
        assertThat(OutputCaseService.thresholdFactProblems(blueprint(List.of(fact("72시간째 미반납 건은 연체로 처리되었다"), fact("71시간째 미반납 건은 정상으로 처리되었다")), what, "72시간 초과만 연체"))).isEmpty();
        assertThat(OutputCaseService.thresholdFactProblems(blueprint(List.of(fact("80시간째 미반납 건은 연체로 처리되었다"), fact("90시간째 미반납 건은 연체로 처리되었다")), what, "72시간 초과만 연체"))).hasSize(1);
    }

    @Test
    @DisplayName("6번: 설계도 프롬프트는 경계 값의 결과를 규칙이 아니라 다른 건의 기록으로 쓰게 한다(M2와 M5 함께)")
    void promptSaysRecordNotRule() {
        assertThat(OutputPromptService.BP_DEV_OUTPUT).contains("record of another case").contains("never as a rule").contains("M5");
    }

    private static ReviewResultDto.Violation violation(String item, String quote) {
        return new ReviewResultDto.Violation(item, quote, "case:required_1", "고친다");
    }

    @Test
    @DisplayName("7번: 설계도 조기 점검의 M2 지적은 경고로만 두고 M5, M4 는 그대로 고칠 문제로 둔다")
    void earlyReviewM2IsOnlyWarning() {
        var split = TaskReviewService.earlySplit(List.of(violation("M2", "근거가 둘을 못 가름"), violation("M5", "규칙 문장"), violation("M4", "못 박힌 선택"),
                new ReviewResultDto.Violation("Q3", "품질", "fact", "경고")));
        assertThat(split.warnings()).hasSize(1).first().asString().contains("M2");
        assertThat(split.problems()).hasSize(2);
        assertThat(split.problems().get(0)).startsWith("M5");
        assertThat(split.problems().get(1)).startsWith("M4");
        assertThat(TaskReviewService.earlySplit(List.of(violation("M2", "x"))).problems()).isEmpty();
    }

    private static GenCheckResultDto fail(String name, String detail) {
        return new GenCheckResultDto(name, false, detail);
    }

    @Test
    @DisplayName("8번: 같은 이유 2번 연속 실패는 한 번 올림으로 미루고, 올린 뒤에도 같으면 멈춘다")
    void sameFailureLiftsOnceThenStops() {
        RegenBudgetService b = new RegenBudgetService(PROPS, 1.0, 1.0, "BATCH");
        List<GenCheckResultDto> f = List.of(fail("사례 근거 문장 확인", "사례의 근거 문장이 글에 없습니다: required_1: 17:00 접수 건은 다음 날 처리되었다"));
        assertThat(b.sameFailureAgain(f)).isFalse();
        assertThat(b.sameFailureAgain(f)).isTrue();
        assertThat(b.lift()).isTrue();
        assertThat(b.sameFailDetail()).isNull();
        assertThat(b.budgetRecord()).containsEntry("lifted", true);
        assertThat(b.sameFailureAgain(f)).isTrue(); // 올린 뒤에도 같다: 멈춘다
        assertThat(b.lift()).isFalse(); // 올림은 한 번뿐
        assertThat(b.sameFailDetail()).contains("연달아");
    }

    @Test
    @DisplayName("8번: 올린 뒤 이유가 바뀌면 계속하고, 정답 키 교착 정지는 올리지 않는다")
    void liftIsNotForKeyGateDeadlock() {
        RegenBudgetService b = new RegenBudgetService(PROPS, 1.0, 1.0, "BATCH");
        List<GenCheckResultDto> f = List.of(fail("사례 근거 문장 확인", "사례의 근거 문장이 글에 없습니다: required_1: 17:00 접수 건은 다음 날 처리되었다"));
        b.sameFailureAgain(f);
        b.sameFailureAgain(f);
        b.lift();
        assertThat(b.sameFailureAgain(List.of(fail("사례 근거 문장 확인", "사례의 근거 문장이 글에 없습니다: required_2: 16:59 접수 건은 당일 처리되었다")))).isFalse();

        RegenBudgetService key = new RegenBudgetService(PROPS, 1.0, 1.0, "BATCH");
        GenCheckResultDto k = fail(TaskPipelineService.KEY_GATE, "정답 키 문제");
        key.sameFailureAgain(List.of(k));
        key.sameFailureAgain(List.of(fail("다른 검사", "a")));
        key.sameFailureAgain(List.of(k));
        key.sameFailureAgain(List.of(fail("다른 검사", "b")));
        assertThat(key.sameFailureAgain(List.of(k))).isTrue(); // 정답 키 점검 3번째 실패
        assertThat(key.lift()).isFalse();
    }

    @Test
    @DisplayName("8번: 검사가 지목한 문장이 글에 정규화하면 실제 있으면 검사 오탐 의심으로 남긴다")
    void falseAlarmSuspectedWhenSentenceIsInText() {
        List<GenCheckResultDto> failed = List.of(fail("사실 문장 확인", "글에 그대로 들어가지 않은 사실·예가 있습니다: 17:00 접수 건은 다음 날 처리되었다 / 짧음"));
        List<String> pointed = StageRouteService.pointedSentences(failed);
        assertThat(pointed).containsExactly("17:00 접수 건은 다음 날 처리되었다");
        // 띄어쓰기와 문장부호만 다른 글은 있는 것으로 본다. 정말 없는 문장은 아니다
        String text = "참고 기록\n17:00 접수 건은  다음 날 처리되었다.\n그 밖의 내용";
        assertThat(StageRouteService.presentIn(text, pointed)).hasSize(1);
        assertThat(StageRouteService.presentIn("전혀 다른 글입니다 여러 줄", pointed)).isEmpty();

        RegenBudgetService b = new RegenBudgetService(PROPS, 1.0, 1.0, "BATCH");
        b.sameFailureAgain(failed);
        assertThat(b.sameFailureAgain(failed)).isTrue();
        b.noteFalseAlarm(StageRouteService.presentIn(text, pointed));
        assertThat(b.sameFailDetail()).contains("검사 오탐 의심");
        assertThat(b.budgetRecord()).containsKey("checkFalseAlarmSuspected");
    }

    @Test
    @DisplayName("9번: 못 읽은 배치 응답의 stop_reason 과 원문 앞 200자만 줄바꿈 없이 남긴다")
    void unreadableNoteKeepsStopReasonAndFirst200() {
        String raw = "```json\n" + "가".repeat(300);
        String note = BatchCallService.unreadableNote(new com.pair.infra.ai.BatchClient.Answer(true, raw, 5, 5, 0, "max_tokens", null), "JSON 아님");
        assertThat(note).startsWith("stop_reason=max_tokens").contains("이유=JSON 아님").doesNotContain("\n");
        assertThat(note.substring(note.indexOf("자: ") + 3)).hasSize(200);
        assertThat(BatchCallService.unreadableNote(new com.pair.infra.ai.BatchClient.Answer(true, null, 0, 0, 0, null, null), null)).contains("stop_reason=none");
    }

    @Test
    @DisplayName("12번: 설계도가 끊겨 이어 만드는 것은 재시작 예산과 따로 최대 1번 센다")
    void blueprintResumeIsSeparateFromRestarts() {
        RegenBudgetService b = new RegenBudgetService(PROPS, 1.0, 1.0, "BATCH");
        assertThat(b.canResume(TaskPipelineService.Stage.BLUEPRINT)).isTrue();
        b.useResume(TaskPipelineService.Stage.BLUEPRINT);
        assertThat(b.canResume(TaskPipelineService.Stage.BLUEPRINT)).isFalse(); // 이어 만들기는 1번뿐
        // 재시작 예산은 그대로라 설계도 문제가 오면 설계도부터 다시 할 수 있다
        assertThat(b.decide(true, true, java.util.Set.of("test"))).isEqualTo(RegenBudgetService.Redo.RESTART);
        b.use(RegenBudgetService.Redo.RESTART, java.util.Set.of("test"));
        assertThat(b.decide(true, true, java.util.Set.of("test"))).isEqualTo(RegenBudgetService.Redo.STOP);
        // 글, 테스트 이어 만들기 예산은 건드리지 않는다
        assertThat(b.canResume(TaskPipelineService.Stage.WRITING)).isTrue();
        assertThat(b.canResume(TaskPipelineService.Stage.CODE)).isTrue();
        assertThat(b.budgetRecord()).containsEntry("blueprintResumes", 1).containsEntry("restarts", 1);
    }

    @Test
    @DisplayName("4번: 결함, api, 사례의 기대 결과, 사례 개수가 달라지면 전부 다시 돈다")
    void otherCellsForceFullRestart() {
        var before = plan(List.of(fact("접수 마감은 17시이다")), FLAWS, cases("근거"), List.of("기존: A.cut(): int"));
        var flawChanged = plan(List.of(fact("접수 마감은 17시이다")),
                List.of(new BlueprintDto.Flaw("경계", "A.cut", "다른 근거", "required_1", "", "", "", "", "")), cases("근거"), List.of("기존: A.cut(): int"));
        var apiChanged = plan(List.of(fact("접수 마감은 17시이다")), FLAWS, cases("근거"), List.of("기존: A.cut(): long"));
        var expectedChanged = plan(List.of(fact("접수 마감은 17시이다")), FLAWS,
                List.of(new CasePlan("required_1", "17시 접수", "SAME", "근거", true), new CasePlan("required_2", "16시 접수", "TODAY", "16시 접수 건은 당일 처리되었다", false)), List.of("기존: A.cut(): int"));
        var fewerCases = plan(List.of(fact("접수 마감은 17시이다")), FLAWS, cases("근거").subList(0, 1), List.of("기존: A.cut(): int"));
        assertThat(StageRouteService.textCellsOnly(before, flawChanged)).isFalse();
        assertThat(StageRouteService.textCellsOnly(before, apiChanged)).isFalse();
        assertThat(StageRouteService.textCellsOnly(before, expectedChanged)).isFalse();
        assertThat(StageRouteService.textCellsOnly(before, fewerCases)).isFalse();
        assertThat(StageRouteService.textCellsOnly(null, before)).isFalse();
    }
}
