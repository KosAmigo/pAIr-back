package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.CaseInputDto;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.DevCodeDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevOutputAnswerDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevWritingDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.dto.ReviewResultDto;
import com.pair.domain.taskgen.service.OutputTaskFixtures.FakeRunner;
import com.pair.domain.taskgen.service.TaskPipelineServiceTest.StageAi;
import com.pair.global.config.TaskGenProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발(출력 비교형) 7차 검토 고치기: 근거 점검 앞당기기, 사례 값 충돌을 사례 단계 안에서, 한 글자 ID·날짜 모순·ID 꼴, 시연 검출 */
class DevReview7Test {

    private static final TaskGenProperties PROPS = new TaskGenProperties(null, null, null, null, null);

    private static StageAi ai(CaseInputDto... caseReplies) {
        StageAi ai = new StageAi().add(DevOutputBlueprintDto.class, OutputTaskFixtures.blueprint()).add(DevWritingDto.class, OutputTaskFixtures.writing())
                .add(DevCodeDto.class, OutputTaskFixtures.code()).add(DevOutputAnswerDto.class, OutputTaskFixtures.answer());
        for (CaseInputDto c : caseReplies) ai.add(CaseInputDto.class, c);
        return ai;
    }

    private static TaskPipelineService.Run<DevDraftDto> run(StageAi ai) {
        return new DevPipelineService(ai, PROPS, true, new FakeRunner(), new OutputMainService()).start(OutputTaskFixtures.FORM);
    }

    private static GenCheckResultDto check(TaskPipelineService.Run<DevDraftDto> run, String name) {
        return run.checks().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
    }

    // ---- 1. 근거 점검을 사례 단계 직후로 ----

    @Test
    @DisplayName("사례 단계 직후 테스트 근거 점검이 돌고, 통과하면 마지막 품질 게이트가 같은 점검을 다시 하지 않는다")
    void earlyBackingPassSkipsLateGate() {
        var run = run(ai(OutputTaskFixtures.caseInputs(Map.of())));

        run.create(s -> {});

        assertThat(check(run, TaskPipelineService.BACKING_GATE).ok()).isTrue();
        assertThat(run.backingChecked()).isTrue();
    }

    @Test
    @DisplayName("사례 단계 끝에서 고른 근거가 사례의 근거가 되고, 근거 점검 입력에 그 근거가 들어간다")
    void chosenBasisReplacesPlannedBasis() {
        var pool = OutputBasisService.pool(OutputTaskFixtures.blueprint().facts());
        var cases = OutputTaskFixtures.blueprint().plans().stream().filter(c -> !c.name().startsWith(OutputCaseDto.SAMPLE)).toList();
        StageAi ai = ai(OutputTaskFixtures.caseInputs(Map.of()));
        ai.add(com.pair.domain.taskgen.dto.BasisPickDto.class, new com.pair.domain.taskgen.dto.BasisPickDto(
                cases.stream().map(c -> new com.pair.domain.taskgen.dto.BasisPickDto.Item(c.name(), List.of(1), "calc")).toList()));
        var run = run(ai);

        DevDraftDto draft = run.create(s -> {});

        assertThat(draft.cases().stream().filter(c -> !c.sample())).extracting(OutputCaseDto::basis).containsOnly(pool.getFirst().text());
        var bp = BlueprintService.normalized(OutputTaskFixtures.blueprint().toBlueprint(), false);
        assertThat(TaskReviewService.devInput(TaskReviewService.Check.BACKING, OutputTaskFixtures.FORM, bp, draft)).contains("근거 문장: " + pool.getFirst().text());
    }

    @Test
    @DisplayName("근거 점검이 근거가 안 가른다고 하면 설계도부터가 아니라 사례 단계만 다시 가리킨다(근거는 사례 단계 끝에서 다시 고른다)")
    void earlyBackingFailureRoutesToCases() {
        StageAi ai = ai(OutputTaskFixtures.caseInputs(Map.of()));
        ai.add(ReviewResultDto.class, new ReviewResultDto(List.of())); // 설계도 조기 점검
        ai.add(ReviewResultDto.class, new ReviewResultDto(List.of(new ReviewResultDto.Violation("M2", "ADD 모자 15550 1", "hiddenCase:required_2",
                "근거는 한 건 값이라 건별 버림과 합산 후 버림이 같은 값이다", "BLUEPRINT"))));
        var run = run(ai);

        run.create(s -> {});

        GenCheckResultDto gate = check(run, TaskPipelineService.BACKING_GATE);
        assertThat(gate.ok()).isFalse();
        assertThat(gate.needsRegeneration()).isTrue();
        assertThat(run.backingChecked()).isFalse();
        assertThat(DevOutputRunService.owners(gate, List.of())).contains(TaskPipelineService.Stage.CASES).doesNotContain(TaskPipelineService.Stage.BLUEPRINT);
    }

    @Test
    @DisplayName("설계도 조기 점검은 M2(근거가 정답과 오답 규칙을 못 가름)도 낼 수 있고, 입력에 근거 문장과 기대 오답이 들어간다")
    void blueprintReviewKnowsM2() {
        assertThat(TaskReviewService.Check.BLUEPRINT.ids).contains("M2", "M4", "M5");
        StageAi ai = new StageAi();
        ai.add(ReviewResultDto.class, new ReviewResultDto(List.of(new ReviewResultDto.Violation("M2", "근거", "case:required_1", "근거를 두 규칙이 갈리는 값으로 바꾼다"))));
        var bp = BlueprintService.normalized(OutputTaskFixtures.blueprint().toBlueprint(), false);

        TaskReviewService reviewer = new TaskReviewService(new StageCallService(ai, PROPS, true));
        List<String> problems = reviewer.outputBlueprintProblems(bp, List.of());

        assertThat(problems).isEmpty(); // 설계도 조기 점검의 M2 는 경고로만 둔다(실제 출력으로 하는 근거 점검이 마지막)
        assertThat(reviewer.earlyWarnings()).hasSize(1).first().asString().contains("M2");
        assertThat(ai.users.getFirst()).contains("근거 문장:", "함정에 빠진 기대 오답:");
        // 근거 판정은 사례 단계 끝에서 근거를 고른 뒤 실제 출력으로 하는 근거 점검이 맡는다: 프롬프트는 설계도의 어림 기대 값으로 M2 를 계산시키지 않는다
        assertThat(TaskPromptService.check("blueprint-leak-output")).contains("(M2)는 여기서 보지 않습니다").doesNotContain("직접 계산");
    }

    // ---- 2. 사례 값 충돌을 사례 단계 안에서 ----

    @Test
    @DisplayName("설명의 시연 문장과 값이 같은 사례는 사례 단계 안에서 그 사례만 다시 쓰고(금지 값을 알려 주고) 마지막 검사도 통과한다")
    void overlapIsRewrittenInsideCaseStage() {
        // 설명에 "25,000원으로 20,000원어치" 가 있다: required_2 가 같은 두 값을 쓰면 겹친다
        CaseInputDto first = OutputTaskFixtures.caseInputs(Map.of("required_2", "ADD 모자 25000 1\nADD 양말 20000 1\nPOINTS"));
        CaseInputDto second = new CaseInputDto(List.of(new CaseInputDto.Item("required_2", OutputTaskFixtures.INPUTS.get("required_2"))));
        StageAi ai = ai(first, second);
        var run = run(ai);

        run.create(s -> {});

        assertThat(ai.order.stream().filter(t -> t == CaseInputDto.class)).hasSize(2);
        assertThat(ai.users.get(ai.order.indexOf(CaseInputDto.class))).contains("[금지 값", "25000", "20000");
        String retry = ai.users.get(ai.order.lastIndexOf(CaseInputDto.class));
        assertThat(retry).contains("required_2", "입력 값").doesNotContain("required_1:");
        assertThat(check(run, OutputQualityService.CASE_OVERLAP).ok()).isTrue();
        assertThat(check(run, OutputCaseService.CASE_INPUT_CHECK).ok()).isTrue();
    }

    @Test
    @DisplayName("금지 값 목록은 설명, 업무 자료, 공개 예시의 두 자리 이상 수와 날짜·시각, 공개 예시의 낱말을 모으고 한 자리 수는 뺀다")
    void forbiddenValuesCollectsVisibleValues() {
        OutputCaseDto sample = new OutputCaseDto("sample_1", "", false, "", "ADD 노트 10000 2\nPOINTS\n", null);
        String text = OutputQualityService.forbiddenValues(List.of("한도 350원이고 3건을 처리했다."), "2026-06-12 15:00 회의, 09:40 접수", List.of(sample));

        assertThat(text).contains("[금지 값", "350", "10000", "2026-06-12", "09:40", "노트", "공개 예시의 이름");
        assertThat(text).doesNotContain("숫자: 3,");
        assertThat(OutputQualityService.forbiddenValues(List.of("값 없음"), "", List.of())).isEmpty();
    }

    // ---- 3. Q8, Q2 코드 검사 ----

    @Test
    @DisplayName("CSV 행이나 표의 칸이 종류 이름에 한 글자만 붙은 이름(공급처가, 품목나)이면 걸리고, 문장 속 조사와 실제 낱말은 걸리지 않는다")
    void labelCellIds() {
        assertThat(OutputQualityService.badIdsInText("**윤서진** (05-02 10:00): 이런 행이 들어왔어요 `2026-04-28,공급처가,품목나,-`")).contains("공급처가", "품목나");
        assertThat(OutputQualityService.badIdsInText("2026-04-28,들찬농산,감자,-\n2026-04-29,한빛상사,양파,6800")).isEmpty();
        assertThat(OutputQualityService.badIdsInText("공급처가 늦게 보냈다고 했고 품목나 판매처가 다르다.")).isEmpty();
        assertThat(OutputQualityService.badIdsInText("품목,회원가,상품가\n1,2,3")).isEmpty();
        assertThat(OutputQualityService.badIdsInInput("ADD 품목나 100\nADD 감자 200")).containsExactly("품목나");
        assertThat(OutputQualityService.idsInText("a,공급처가,b,c").needsRegeneration()).isTrue();
    }

    @Test
    @DisplayName("이슈나 회의록 안의 데이터 행이 자료 날짜(등록일, 가장 늦은 댓글)보다 늦으면 시간 모순으로 걸린다")
    void artifactDateContradiction() {
        String issue = "# ISSUE-6398: 식비 정산 문의\n상태: 처리 중 / 담당: 김서연 / 등록일: 2026-05-02\n\n**윤서진** (05-03 10:00): 이런 행이 들어왔어요\n`2026-10-02,들찬,감자,-`\n";
        GenCheckResultDto bad = OutputQualityService.artifactDates(List.of(new DevWritingDto.Artifact("issues/ISSUE-6398.md", issue)));
        assertThat(bad.needsRegeneration()).isTrue();
        assertThat(bad.detail()).contains("2026-10-02", "2026-05-02");
        assertThat(bad.stages()).containsExactly("WRITING");

        String fine = issue.replace("2026-10-02", "2026-04-28");
        assertThat(OutputQualityService.artifactDates(List.of(new DevWritingDto.Artifact("issues/ISSUE-6398.md", fine))).ok()).isTrue();
        // 댓글 시각까지는 허용한다(06-01 댓글이 인용한 05-30 행)
        String later = issue.replace("(05-03 10:00)", "(06-01 10:00)").replace("2026-10-02", "2026-05-30");
        assertThat(OutputQualityService.artifactDates(List.of(new DevWritingDto.Artifact("issues/ISSUE-6398.md", later))).ok()).isTrue();

        String meeting = "# 6월 12일 회의 (2026-06-12)\n## 안건\n1. 정산\n- 박준호: 2026-07-01,들찬,감자,6800 행이 있었다.\n";
        assertThat(OutputQualityService.artifactDates(List.of(new DevWritingDto.Artifact("docs/meeting-0612.md", meeting))).ok()).isFalse();
        // 로그, 정책 문서는 보지 않는다
        assertThat(OutputQualityService.artifactDates(List.of(new DevWritingDto.Artifact("logs/2026-06-orders.log", "2026-07-01,a,b,c\n"))).ok()).isTrue();
    }

    @Test
    @DisplayName("명령이 ID 값을 받는데 업무 자료에 같은 꼴 ID 가 없으면 실패(13차부터, 글 단계에서 고침), 작성 입력에는 같은 꼴로 쓰라는 줄이 붙는다")
    void idShapeWarning() {
        CommandListDto list = new CommandListDto("RefundDesk", "refund.RefundDesk", null, null, null, null, null, List.of(),
                List.of(new Command("REFUND", Kind.QUERY, List.of(ArgType.STRING, ArgType.INT), "refund", Output.INT)));
        List<String> api = List.of("기존: RefundDesk.refund(String orderId, long amount): long");
        List<OutputCaseDto> cases = List.of(new OutputCaseDto("required_1", "", false, "b", "REFUND ORD-1042 500\n", "400\n"));

        GenCheckResultDto missing = OutputQualityService.idShape(list, api, cases, "달빛 주문은 환불했고 새봄 주문은 거절했다.");
        assertThat(missing.ok()).isFalse();
        assertThat(missing.needsRegeneration()).isTrue();
        assertThat(missing.stages()).containsExactly("WRITING");
        assertThat(OutputQualityService.idShape(list, api, cases, "달빛(ORD-7781) 주문은 환불했다.").ok()).isTrue();
        assertThat(OutputQualityService.idShape(list, List.of("기존: RefundDesk.refund(String customer, long amount): long"), cases, "달빛").ok()).isTrue();

        String line = OutputIdService.writingLine(list, api);
        assertThat(line).contains(OutputIdService.prefixOf(list) + "-NNNN");
        assertThat(OutputIdService.writingLine(list, List.of("기존: RefundDesk.refund(String customer, long amount): long"))).isEmpty();
    }

    // ---- 5. Q7 시연 검출 ----

    @Test
    @DisplayName("시연 검출: 사례 입력 값 둘 이상과 기대 출력 값이 한 문장에 있어야 센다(무관한 한 자리 수 문장은 세지 않는다)")
    void demosNeedTwoInputValues() {
        OutputCaseDto c = new OutputCaseDto("required_1", "", false, "", "PAY 40000 5000\nPAY 20000 3000\n", "2000\n1000\n");
        String art = "회의록: 40,000원과 5,000원 건의 수수료는 2,000원이었다. 20,000원과 3,000원 건은 1,000원이었다. 교정본 2부를 돌렸고 참석자 8명이 있었다. 40,000원 건은 따로 본다.";

        GenCheckResultDto r = OutputQualityService.artifactDemos(List.of(c), List.of("설명이다."), art, List.of());

        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("2개");
        assertThat(OutputQualityService.artifactDemos(List.of(c), List.of("설명이다."), "교정본 2부와 참석자 8명. 40,000원 건은 따로 본다.", List.of()).ok()).isTrue();
    }
}
