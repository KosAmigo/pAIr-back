package com.pair.domain.report.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
        String hint = RubricService.checksFor(true).stream().map(RubricService.Check::judgeHint)
                .filter(h -> h != null && !h.isBlank()).findFirst().orElseThrow();

        String full = ReportQaMaterialService.taskText(task(), true);
        String applicant = ReportQaMaterialService.taskText(task(), false);

        assertThat(full).contains(hint);
        assertThat(applicant).doesNotContain(hint);
        assertThat(applicant).contains("우편번호를 정리하는 과제").contains("5자리로 맞춘다").contains("U1").contains("(배점 4)");
        assertThat(ReportQaMaterialService.taskText(task())).isEqualTo(full);
    }
}
