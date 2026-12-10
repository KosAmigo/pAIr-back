package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BizSentenceFixDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.FillerDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.TaskGenProperties;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 자료 전체가 품질 게이트(한도 1.5배)에 조금 모자라면 같은 시도 안에서 관련 적은 자료를 덧붙인다 */
class BizTopUpTotalTest {

    private static final TaskGenProperties E6 = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, true);
    private static final TaskGenRequest BIZ_FORM = new TaskGenRequest("BIZ", "캠페인 검토", "지표 정의 차이", "SELF", 20);

    private static FillerDto filler(int textRepeat, int csvRows) {
        String text = ("집행 점검 회의에서 일정과 예산 집행 현황을 확인하고 다음 점검 일정을 정했다.\n\n").repeat(textRepeat);
        String csv = "캠페인,월,금액\n" + "가을,9월,1200\n".repeat(csvRows);
        return new FillerDto(List.of(new DevDraftDto.FileDraft("자료/지난 회의록.pdf", text), new DevDraftDto.FileDraft("자료/타 캠페인 집행.csv", csv)));
    }

    private static TaskPipelineServiceTest.StageAi ai(FillerDto first, FillerDto... later) {
        BlueprintDto b = TaskPipelineServiceTest.bizBlueprint().withMaterials(List.of("자료/검토 안내.pdf", "자료/운영 메모.pdf"),
                List.of(new BlueprintDto.Filler("자료/지난 회의록.pdf", "지난 분기 회의", true), new BlueprintDto.Filler("자료/타 캠페인 집행.csv", "다른 캠페인 집행표", true)));
        var ai = new TaskPipelineServiceTest.StageAi().add(BlueprintDto.class, b).add(com.pair.domain.taskgen.dto.BizWritingDto.class, TaskPipelineServiceTest.bizWriting(" " + "가".repeat(3600)))
                .add(com.pair.domain.taskgen.dto.BizQuestionsDto.class, TaskPipelineServiceTest.bizQuestions()).add(com.pair.domain.taskgen.dto.BizAnswerDto.class, TaskPipelineServiceTest.bizAnswer())
                .add(BizSentenceFixDto.class, new BizSentenceFixDto(List.of())).add(FillerDto.class, first);
        for (var f : later) ai.add(FillerDto.class, f);
        return ai;
    }

    private static GenCheckResultDto total(TaskPipelineService.Run<BizDraftDto> run) {
        return run.checks().stream().filter(c -> c.name().equals(TaskPipelineService.M6_TOTAL_CHECK)).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("자료 전체가 품질 게이트에 조금(한도의 20% 이내) 모자라면 같은 시도 안에서 덧붙여 M6 총량 검사를 통과한다")
    void smallDeficitIsToppedUpInSameAttempt() {
        var short1 = filler(40, 500); // 전체 약 12000자에서 몇백 자 모자람
        var ai = ai(short1, short1, filler(120, 500));
        var run = new BizPipelineService(ai, E6).start(BIZ_FORM);
        run.create(s -> {});

        assertThat(total(run).ok()).as(total(run).detail()).isTrue();
        assertThat(run.blueprintFixes()).anyMatch(n -> n.contains("같은 시도 안에서 관련 적은 자료를 덧붙임"));
        assertThat(ai.order.stream().filter(FillerDto.class::equals).count()).isEqualTo(3);
    }

    @Test
    @DisplayName("아주 많이 모자라면(한도의 45% 초과) 덧붙이지 않고 다음 시도가 필러를 다시 쓴다")
    void bigDeficitIsLeftForNextAttempt() {
        var tiny = filler(40, 100);
        var run = new BizPipelineService(ai(tiny), E6).start(BIZ_FORM);
        run.create(s -> {});

        assertThat(total(run).ok()).isFalse();
        assertThat(run.plannedStages(run.checks().stream().filter(GenCheckResultDto::needsRegeneration).toList())).contains("FILLER");
    }

    @Test
    @DisplayName("이미 품질 게이트 이상이면 덧붙이지 않는다")
    void enoughTotalIsLeftAlone() {
        var run = new BizPipelineService(ai(filler(120, 800)), E6).start(BIZ_FORM);
        run.create(s -> {});

        assertThat(total(run).ok()).isTrue();
        assertThat(run.blueprintFixes()).noneMatch(n -> n.contains("같은 시도 안에서"));
    }
}
