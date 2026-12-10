package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.AltSolutionDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.GenStepDto;
import com.pair.domain.taskgen.dto.ReviewResultDto;
import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.entity.GenStep;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 진행 알림의 단계 키가 계획 순서대로 나오고, 다시 만들면 시도 번호와 다시 도는 단계가 붙는지 본다 */
class GenStepProgressTest {

    private static final TaskGenRequest FORM = TaskGenFixtures.form();
    private static final AltSolutionDto ALT = new AltSolutionDto(List.of(new DevDraftDto.FileDraft("src/shop/Cart.java", "package shop;\nclass Cart {}\n")));

    private static DevDraftDto draft(String line) {
        return TaskGenFixtures.edit(TaskGenFixtures.good(), b -> b.description(List.of("쿠폰 두 장을 쓰면 결제 금액이 이상합니다.", line)));
    }

    private static TaskPipelineServiceTest.StageAi ai(ReviewResultDto... reviews) {
        var ai = new TaskPipelineServiceTest.StageAi().add(AltSolutionDto.class, ALT);
        for (var r : reviews) ai.add(ReviewResultDto.class, r);
        return ai;
    }

    @Test
    @DisplayName("한 번에 통과하면 코드 검사, AI 검사, 저장 순서이고 시도 1, 다시 도는 단계 없음")
    void firstAttempt() {
        var h = new TaskReviewLoopTest.Harness(ai(new ReviewResultDto(List.of())), new TaskReviewLoopTest.FakeRun(List.of(draft("금액을 확인하세요."))), null);
        List<GenStepDto> got = new ArrayList<>();
        h.generate(FORM, 1, got::add);

        assertThat(got).extracting(GenStepDto::key).containsExactly(GenStep.CODE_CHECK, GenStep.GATE, GenStep.SAVE);
        assertThat(got).allSatisfy(s -> {
            assertThat(s.attempt()).isEqualTo(1);
            assertThat(s.redo()).isEmpty();
        });
    }

    @Test
    @DisplayName("품질 게이트가 걸려 다시 만들면 시도 2, 다시 도는 단계 키가 붙는다")
    void redoRaisesAttempt() {
        var run = new TaskReviewLoopTest.FakeRun(List.of(draft("원인을 찾아 고치세요."), draft("금액을 확인하세요."))) {
            @Override
            public List<String> plannedStages(List<GenCheckResultDto> failed) {
                return List.of("WRITING", "ANSWER", "REVIEW");
            }
        };
        var bad = new ReviewResultDto(List.of(new Violation("M5", "원인을 찾아 고치세요.", "description", "원인 문장을 지운다")));
        var h = new TaskReviewLoopTest.Harness(ai(bad, new ReviewResultDto(List.of())), run, null);
        List<GenStepDto> got = new ArrayList<>();
        h.generate(FORM, 1, got::add);

        assertThat(got).extracting(GenStepDto::key).containsExactly(GenStep.CODE_CHECK, GenStep.GATE, GenStep.CODE_CHECK, GenStep.GATE, GenStep.SAVE);
        assertThat(got.get(1).attempt()).isEqualTo(1);
        assertThat(got.get(1).redo()).isEmpty();
        assertThat(got.get(2).attempt()).isEqualTo(2);
        assertThat(got.get(2).redo()).containsExactly(GenStep.WRITING, GenStep.ANSWER);
        assertThat(got.getLast().attempt()).isEqualTo(2);
    }

    @Test
    @DisplayName("계획: 개발 10단계, 비개발 9단계, 계획에 없는 이름은 찾지 못하고, 이름에 가운데점이 없다")
    void plans() {
        assertThat(GenStep.plan("DEV")).hasSize(10);
        assertThat(GenStep.plan("BIZ")).hasSize(9).doesNotContain(GenStep.CODE, GenStep.TRANSLATE);
        assertThat(GenStep.find("REVIEW")).isNull();
        assertThat(GenStep.values()).extracting(GenStep::label).noneMatch(n -> n.contains("·"));
    }
}
