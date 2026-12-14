package com.pair.domain.report.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.report.dto.ReportQaMaterialDto;
import com.pair.domain.scoring.service.AdditiveRubricService;
import com.pair.domain.scoring.service.RubricService;
import com.pair.domain.task.entity.Task;

/** 응시자 모드의 과제 글에는 채점 기준의 숨은 힌트(judgeHint)가 없다 */
class ReportQaMaterialServiceTest {

    private static Task task() {
        Task t = new Task(1L, "T-1", "우편번호 정리", "DEV", 30, Task.Usage.SELF, Task.Status.OPEN, null, null, Instant.now());
        t.setContent("우편번호를 정리하는 과제", "5자리로 맞춘다", null);
        return t;
    }

    @Test
    @DisplayName("전체 모드는 기준표 힌트까지, 응시자 모드는 코드와 이름과 배점만")
    void applicantTaskTextHasNoHints() {
        String hint = AdditiveRubricService.checksFor(true).stream().map(RubricService.Check::judgeHint)
                .filter(h -> h != null && !h.isBlank()).findFirst().orElseThrow();

        String full = ReportQaMaterialService.taskText(task(), true);
        String applicant = ReportQaMaterialService.taskText(task(), false);

        assertThat(full).contains(hint);
        assertThat(applicant).doesNotContain(hint);
        assertThat(applicant).contains("우편번호를 정리하는 과제").contains("5자리로 맞춘다").contains("A1").contains("(배점 4)");
        assertThat(ReportQaMaterialService.taskText(task())).isEqualTo(full);
    }

    @Test
    @DisplayName("숨김 검사는 실제 채점이 쓰는 가산식 기준표의 힌트를 거른다")
    void hiddenCheckCoversAdditiveHints() {
        List<String> hints = ReportQaMaterialService.rubricHints(task());
        assertThat(hints).isNotEmpty();
        assertThat(hints).containsAll(AdditiveRubricService.checksFor(true).stream()
                .map(RubricService.Check::judgeHint).filter(h -> h != null && !h.isBlank()).toList());

        String hint = hints.getFirst();
        ReportQaMaterialDto applicant = new ReportQaMaterialDto("총점 10 / 100", ReportQaMaterialService.taskText(task(), false), true, hints);
        assertThat(ReportQaAgentService.leaksHidden(applicant, "이 항목의 기준은 " + hint)).isTrue();
    }

    @Test
    @DisplayName("채점 결과 글의 상태는 한국어로 나간다")
    void scoresTextUsesKoreanStatus() throws Exception {
        String report = "{\"attemptId\":1,\"total\":9,\"max\":100,\"items\":[{\"key\":\"usage\",\"name\":\"AI 활용력\",\"score\":3,\"max\":20,\"checks\":["
                + "{\"code\":\"A1\",\"label\":\"목표를 밝힘\",\"status\":\"NOT_SHOWN\",\"points\":4,\"earned\":0},"
                + "{\"code\":\"S2\",\"label\":\"큰 감점\",\"status\":\"DEDUCTED\",\"points\":4,\"earned\":0},"
                + "{\"code\":\"A3\",\"label\":\"형식을 정함\",\"status\":\"AWARDED\",\"points\":3,\"earned\":3}]}]}";
        String text = ReportQaMaterialService.scoresText(new com.fasterxml.jackson.databind.ObjectMapper().readTree(report));

        assertThat(text).contains("A1 목표를 밝힘 | 상태 안 보임").contains("S2 큰 감점 | 상태 감점").contains("A3 형식을 정함 | 상태 받음");
        assertThat(text).doesNotContain("NOT_SHOWN").doesNotContain("DEDUCTED").doesNotContain("AWARDED");
    }
}
