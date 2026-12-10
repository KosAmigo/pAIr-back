package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 걸린 검사가 그 자료를 만든 단계로 돌아가는가(과제 생성 구조 개편 1단계 P2) */
class StageRouteFixTest {

    private static GenCheckResultDto fail(String name, String detail) {
        return new GenCheckResultDto(name, false, detail);
    }

    @Test
    @DisplayName("BIZ: 계산식 숫자는 정답 쪽, 다른 문항 정답이 든 보기는 설계도, 문항 글 검사는 문항 글")
    void bizRoutes() {
        assertThat(BizPipelineService.owners(fail(BizCheckService.CALC_NUMBERS, "계산식 숫자 없음"))).containsExactly(Stage.ANSWER);
        assertThat(BizPipelineService.owners(fail(TaskPipelineService.CHOICE_CHECK, "보기에 다른 정답"))).containsExactly(Stage.BLUEPRINT);
        assertThat(BizPipelineService.owners(fail(BizQuestionService.CHECK, "문항 글"))).containsExactly(Stage.QUESTIONS);
    }

    @Test
    @DisplayName("BIZ 형식: 객관식·단답형 개수와 보기 4개는 설계도, 문서 글 문제는 작성, 관련 적은 문서 PDF 문제는 관련 적은 자료")
    void bizFormatRoutes() {
        assertThat(BizCheckService.formatFail("객관식이 2개 이상이어야 합니다.").stages()).containsExactly("BLUEPRINT");
        assertThat(BizCheckService.formatFail("단답형이 2개 이상이어야 합니다.").stages()).containsExactly("BLUEPRINT");
        assertThat(BizCheckService.formatFail("객관식은 보기가 4개여야 합니다: 문항").stages()).containsExactly("BLUEPRINT");
        assertThat(BizCheckService.formatFail("문서 쪽 글이 비어 있습니다: 자료/회의.pdf").stages()).containsExactly("WRITING");
        assertThat(BizCheckService.formatFail("문항의 유형이나 내용이 비어 있습니다.").stages()).containsExactly("QUESTIONS", "ANSWER");

        BlueprintDto bp = TaskPipelineServiceTest.bizBlueprint()
                .withMaterials(List.of("자료/검토 안내.pdf", "자료/운영 메모.pdf"), List.of(new BlueprintDto.Filler("자료/지난 회의록.pdf", "지난 회의", true)));
        GenCheckResultDto fillerPdf = BizCheckService.formatFail("문서를 PDF 로 만들 수 없습니다 (자료/지난 회의록.pdf): 글자");
        GenCheckResultDto fillerPdfNamed = new GenCheckResultDto(BizCheckService.FORMAT, false, fillerPdf.detail(), fillerPdf.level(), fillerPdf.stages());
        assertThat(BizPipelineService.ownersFor(fillerPdfNamed, bp)).containsExactly(Stage.FILLER);
        GenCheckResultDto neededPdf = new GenCheckResultDto(BizCheckService.FORMAT, false, "문서 쪽 글이 비어 있습니다: 자료/검토 안내.pdf", GenCheckResultDto.FAIL, List.of("WRITING"));
        assertThat(BizPipelineService.ownersFor(neededPdf, bp)).containsExactly(Stage.WRITING);
    }

    @Test
    @DisplayName("BIZ 필요한 묶음이 한도를 넘는 M6: 설계도 계획이 이미 넘을 때만 설계도, 아니면 작성")
    void neededPlanOverOnlyWhenBlueprintPlanIsOver() {
        assertThat(BizPipelineService.neededPlanOver(TaskPipelineServiceTest.bizBlueprint(), 20)).isFalse();
    }

    private static BlueprintDto planWith(List<BlueprintDto.Fact> facts, List<BlueprintDto.Case> cases) {
        return new BlueprintDto("t", "s", "c", "k", List.of(), "sc", List.of(), facts, List.of(), List.of(), List.of(), List.of(), null, List.of(), List.of(), List.of(), List.of(), cases);
    }

    @Test
    @DisplayName("15차 course-intake: 테스트 근거 지적이 인용한 문장이 사례 근거뿐이면 설계도로 올리지 않고 사례 단계 표시를 그대로 둔다. 설계도 사실이면 올린다")
    void caseBasisOnlyQuoteStaysInCases() {
        String basis = "금요일 17:40 접수는 월요일 처리로 안내했습니다.";
        String fact = "금요일 17:20 정각에 접수한 건은 다음 영업일 월요일로 처리합니다.";
        BlueprintDto bp = planWith(List.of(new BlueprintDto.Fact(fact, "issues/ISSUE-1.md")),
                List.of(new BlueprintDto.Case("required_2", "금요일 17:20 접수", "월요일", basis, null, null, false)));
        var backing = new GenCheckResultDto(TaskPipelineService.BACKING_GATE, false, "required_2 [required_2] " + basis + " → 정각 경계를 가르는 문장으로 바꾸세요 [단계:CASES]");

        GenCheckResultDto routed = StageRouteService.reroute(bp, backing, List.of());
        assertThat(routed.name()).isEqualTo(TaskPipelineService.BACKING_GATE);
        assertThat(StageRouteService.gateOwners(routed, false)).containsExactly(Stage.CASES);

        var onFact = new GenCheckResultDto(TaskPipelineService.BACKING_GATE, false, "required_2 [required_2] " + fact + " → 문장을 바꾸세요 [단계:CASES]");
        assertThat(StageRouteService.reroute(bp, onFact, List.of()).name()).isEqualTo(TaskPipelineService.BLUEPRINT_SENTENCE_CHECK);
    }

    @Test
    @DisplayName("옛 이름(관문)으로 저장된 단계 문구와 검사 이름도 새 이름(품질 게이트)과 같게 읽는다")
    void oldGateNamesReadAsNew() {
        assertThat(TaskPipelineService.canonicalName(TaskPipelineService.OLD_STEP_REVIEW)).isEqualTo(TaskGeneratorService.STEP_REVIEW);
        assertThat(TaskPipelineService.canonicalName(TaskPipelineService.OLD_GATE_SKIPPED)).isEqualTo(TaskGeneratorService.GATE_SKIPPED);
        assertThat(TaskPipelineService.canonicalName(TaskPipelineService.OLD_BLUEPRINT_SENTENCE_CHECK)).isEqualTo(TaskPipelineService.BLUEPRINT_SENTENCE_CHECK);
        assertThat(TaskPipelineService.canonicalName(TaskGeneratorService.STEP_REVIEW)).isEqualTo(TaskGeneratorService.STEP_REVIEW);
        assertThat(TaskPipelineService.canonicalName("설계도 형식")).isEqualTo("설계도 형식");
        var old = fail(TaskPipelineService.OLD_BLUEPRINT_SENTENCE_CHECK, "옛 기록");
        assertThat(BizPipelineService.owners(old)).containsExactly(Stage.BLUEPRINT);
        assertThat(DevPipelineService.owners(old, List.of())).containsExactly(Stage.BLUEPRINT);
        assertThat(StageRouteService.sameReason(old, fail(TaskPipelineService.BLUEPRINT_SENTENCE_CHECK, "옛 기록"))).isTrue();
    }

    @Test
    @DisplayName("DEV: 분량 대비 시간은 시작 코드와 정답 쪽, 출력 비교형 한자 [사례] 는 사례 단계")
    void devRoutes() {
        assertThat(DevPipelineService.owners(fail(DevCheckService.AMOUNT, "정답 변경 1줄"), List.of())).containsExactly(Stage.CODE, Stage.ANSWER);
        var han = TaskWritingService.hanCheck(Map.of("[사례]", "{\"x\":\"漢字\"}"));
        assertThat(han.ok()).isFalse();
        assertThat(han.stages()).containsExactly("CASES");
    }
}
