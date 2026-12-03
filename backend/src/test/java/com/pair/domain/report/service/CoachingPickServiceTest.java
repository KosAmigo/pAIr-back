package com.pair.domain.report.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.pair.domain.report.service.CoachingPickService.Score;
import com.pair.domain.report.service.CoachingPickService.TaskCandidate;

class CoachingPickServiceTest {

    final CoachingPickService picker = new CoachingPickService();

    final List<Score> scores = List.of(new Score("usage", 20, 20), new Score("control", 10, 20), new Score("delegation", 9, 10),
            new Score("delivery", 40, 40));

    @Test
    void 점수가_낮은_역량을_먼저_고른다() {
        // control 0.5, delegation 0.1 → delegation 은 신호(0.15)에 못 미쳐 control 하나만
        assertThat(picker.pickGrow(scores, Map.of())).containsExactly("control");
    }

    @Test
    void 반복해서_감점된_역량은_점수가_높아도_함께_고른다() {
        // delegation 0.1 + 반복 2번 x 0.15 = 0.4 → control 0.5 다음
        assertThat(picker.pickGrow(scores, Map.of("delegation", 2))).containsExactly("control", "delegation");
    }

    @Test
    void 반복_감점이_많으면_이번_점수가_더_낮은_역량보다_앞선다() {
        assertThat(picker.pickGrow(scores, Map.of("delegation", 4))).containsExactly("delegation", "control");
    }

    @Test
    void 최대_두_개이고_감점이_하나도_없어도_하나는_고른다() {
        assertThat(picker.pickGrow(List.of(new Score("a", 1, 10), new Score("b", 1, 10), new Score("c", 1, 10)), Map.of())).hasSize(2);
        assertThat(picker.pickGrow(List.of(new Score("a", 10, 10), new Score("b", 10, 10)), Map.of())).containsExactly("a");
        assertThat(picker.pickGrow(List.of(), Map.of())).isEmpty();
    }

    private static TaskCandidate task(long id, String origin, boolean solved, String... competencies) {
        return new TaskCandidate(id, "t" + id, "과제 " + id, "dev", 30, origin, List.of(competencies), solved);
    }

    @Test
    void 과제는_안_푼_것만_기출을_먼저_역량이_맞는_것만_두_개() {
        List<TaskCandidate> all = List.of(
                task(1, null, false, "control"),
                task(2, "LIVE_RETIRED", false, "control", "usage"),
                task(3, "LIVE_RETIRED", true, "control"),   // 이미 푼 기출
                task(4, null, false, "delivery"),            // 역량이 다름
                task(5, "LIVE_RETIRED", false, "control"),
                task(6, null, false, "control"));
        assertThat(picker.pickTasks("control", all)).extracting(TaskCandidate::code).containsExactly("t2", "t5");
        assertThat(picker.pickTasks("control", all.subList(0, 1))).extracting(TaskCandidate::code).containsExactly("t1");
        assertThat(picker.pickTasks("decomposition", all)).isEmpty();
    }
}
