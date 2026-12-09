package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto;
import com.pair.domain.taskgen.dto.DevOutputBlueprintDto.CasePlan;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 개발 생성 설계 점검(12-10) 고치기: 부분 수정 뒤 다시 돌 단계, 임계값 사실 검사, 조기 점검 경고, 같은 실패 올림, 이어 만들기 예산, 캐시 표시 */
class DevDesignFixTest {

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
