package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Output;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.FillerDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 18차 전 고치기: 필러 컴파일 실패 경로, 작성 직후 ID 꼴 검사, 정답 키 점검 되먹임, 조건 결합 사실 프롬프트 */
class PreEighteenGatesTest {

    private static final String FILLER_PATH = "src/sorting/SurchargeNoticeTemplate.java";
    private static final String COMPILE_DETAIL = "시작 코드가 Main 과 함께 컴파일되지 않습니다: 컴파일되지 않습니다 (" + FILLER_PATH + ":119 unclosed character literal ; "
            + FILLER_PATH + ":119 illegal character: '\\')";

    private static final List<String> API = List.of("추가: SeatSales.record(String seatId, long amount): void", "기존: SeatSales.total(String seatId): long");

    private static CommandListDto list() {
        return new CommandListDto("SeatSales", "theater.SeatSales", null, null, null, null, null, List.of(),
                List.of(new Command("REC", Kind.ACTION, List.of(ArgType.STRING, ArgType.INT), "record", Output.NONE),
                        new Command("TOTAL", Kind.QUERY, List.of(ArgType.STRING), "total", Output.INT)));
    }

    @Test
    @DisplayName("컴파일 오류가 필러 파일을 가리키면 시작 코드와 정답이 아니라 필러 단계로 보낸다")
    void fillerCompileFailureGoesToFiller() {
        List<String> fillers = List.of(FILLER_PATH, "docs/notice.md");
        for (String name : List.of(OutputCheckService.START_SAMPLE, OutputCheckService.START_FLAW, OutputCheckService.SOLVED, OutputCheckService.WRONG, OutputCheckService.ALT,
                OutputCaseService.START_COMPILE_CHECK)) {
            assertThat(DevOutputRunService.owners(new GenCheckResultDto(name, false, COMPILE_DETAIL), fillers)).as(name).isEqualTo(EnumSet.of(Stage.FILLER));
        }
    }

    @Test
    @DisplayName("컴파일 오류가 필러 파일이 아니거나 컴파일 문제가 아니면 지금까지의 단계로 보낸다")
    void otherFailuresKeepTheirOwners() {
        String own = "시작 코드가 Main 과 함께 컴파일되지 않습니다: 컴파일되지 않습니다 (src/sorting/SortingDesk.java:3 cannot find symbol)";
        assertThat(DevOutputRunService.owners(new GenCheckResultDto(OutputCheckService.START_SAMPLE, false, own), List.of(FILLER_PATH))).containsExactlyInAnyOrder(Stage.CODE, Stage.CASES);
        assertThat(DevOutputRunService.owners(new GenCheckResultDto(OutputCheckService.START_SAMPLE, false, "공개 예시 sample_1 의 출력이 다릅니다 " + FILLER_PATH), List.of(FILLER_PATH)))
                .containsExactlyInAnyOrder(Stage.CODE, Stage.CASES);
    }

    @Test
    @DisplayName("컴파일 오류 문구에 이름이 나온 필러 파일만 골라낸다")
    void pathsNamedInPicksOnlyNamedFiles() {
        FillerDto filler = new FillerDto(List.of(new FileDraft(FILLER_PATH, "class A {}"), new FileDraft("src/sorting/Other.java", "class B {}")));
        assertThat(FillerService.pathsNamedIn(filler, COMPILE_DETAIL)).containsExactly(FILLER_PATH);
        assertThat(FillerService.pathsNamedIn(filler, "src/sorting/SortingDesk.java:3 cannot find symbol")).isEmpty();
        assertThat(FillerService.pathsNamedIn(filler, null)).isEmpty();
        assertThat(FillerService.pathsNamedIn(null, COMPILE_DETAIL)).isEmpty();
    }

    @Test
    @DisplayName("작성 직후 ID 꼴 검사: 접두어 꼴 ID 가 업무 자료에 없으면 실패, 있으면 통과, 명령에 ID 인자가 없으면 통과")
    void idShapeEarly() {
        String prefix = OutputIdService.prefixOf(list());
        GenCheckResultDto missing = OutputQualityService.idShapeEarly(list(), API, "11월 18일 저녁 공연의 가07 좌석은 판매 1석으로 남았다.");
        assertThat(missing.ok()).isFalse();
        assertThat(missing.needsRegeneration()).isTrue();
        assertThat(missing.name()).isEqualTo(OutputQualityService.ID_SHAPE_CHECK);
        assertThat(missing.detail()).contains("[" + prefix + "-NNNN]");
        assertThat(OutputQualityService.idShapeEarly(list(), API, "좌석 " + prefix + "-1842 는 판매 1석이다.").ok()).isTrue();
        assertThat(OutputQualityService.idShapeEarly(list(), API, "좌석 ZZ-1842 는 판매 1석이다.").ok()).isFalse(); // 접두어가 다르면 사례 ID 와 이어지지 않는다
        CommandListDto noId = new CommandListDto("SeatSales", "theater.SeatSales", null, null, null, null, null, List.of(),
                List.of(new Command("TOTAL", Kind.QUERY, List.of(ArgType.INT), "total", Output.INT)));
        assertThat(OutputQualityService.idShapeEarly(noId, List.of("기존: SeatSales.total(long month): long"), "ID 없음").ok()).isTrue();
    }

    @Test
    @DisplayName("정답 키 점검이 걸리면 작성 단계가 자료에 더할 내용(고칠 방향)을 그대로 받고, 문항 문구를 쓰지 말라는 안내는 받지 않는다")
    void writerGetsKeyGateFix() {
        String fix = "M2 [question:1] 8월 설치업체 중 현장 확인 우선 방문 대상으로 표시할 업체는 어디입니까? → 우선 방문 기준의 지연 5일 이상과 설치 13대 이상을 모두 충족해야 하는지 하나만 충족해도 되는지 결합 방식 문장을 자료에 더하세요";
        GenCheckResultDto failed = new GenCheckResultDto(TaskPipelineService.KEY_GATE, false, fix);
        String feedback = TaskWritingService.writerFeedback(List.of(failed), "자료 본문 한 줄이다. 다른 문장이다.");
        assertThat(feedback).contains("자료에 더할 내용", "모두 충족해야 하는지 하나만 충족해도 되는지", "기록 말투").doesNotContain("지적된 문구");
    }

    @Test
    @DisplayName("비개발 설계도 검토와 부분 수정 프롬프트가 조건 결합 사실을 지우지 않게 한다")
    void promptsKeepCombinationFact() throws Exception {
        Path leak = Path.of("src/main/resources/taskgen/review/blueprint-leak.md");
        String text = Files.readString(leak);
        assertThat(text).contains("결합 방식").contains("지우지 않는다");
        assertThat(BlueprintPatchService.input("user", "prev", List.of("문제"))).contains("결합 방식").contains("remove 하지 않습니다");
    }
}
