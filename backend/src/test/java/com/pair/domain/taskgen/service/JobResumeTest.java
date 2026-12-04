package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.ReviewResultDto;
import com.pair.domain.taskgen.service.BatchTestKit.Calls;
import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import com.pair.global.config.TaskGenProperties;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 같은 작업을 다시 돌릴 때(재시작 requeue, 실패 재시도) 프롬프트 입력이 같고 저장된 호출을 재사용하는지 */
class JobResumeTest {

    private static final TaskGenProperties PROPS = new TaskGenProperties(null, null, null, null, null);
    private final Calls calls = new Calls();

    @AfterEach
    void tearDown() {
        JobCallService.unbind();
    }

    private StageCallService startRun(String jobId, TaskPipelineServiceTest.StageAi ai) {
        new JobCallService(jobId, calls.repo, BatchTestKit.JSON).bind();
        return new StageCallService(ai, PROPS, true);
    }

    @Test
    @DisplayName("같은 작업은 다시 돌려도 무작위로 정하는 값(NOTES 기록 형식, 업무 자료 형태와 이름)이 같다")
    void promptRandomIsStablePerJob() {
        new JobCallService("job-a", calls.repo, BatchTestKit.JSON).bind();
        String first = NotesFormatService.pick(JobCallService.promptRandom());
        var kinds = ArtifactService.pickKinds(JobCallService.promptRandom());
        var names = ArtifactService.pickNames(kinds, JobCallService.promptRandom());
        JobCallService.unbind();

        new JobCallService("job-a", calls.repo, BatchTestKit.JSON).bind();
        assertThat(NotesFormatService.pick(JobCallService.promptRandom())).isEqualTo(first);
        var kinds2 = ArtifactService.pickKinds(JobCallService.promptRandom());
        assertThat(kinds2).isEqualTo(kinds);
        assertThat(ArtifactService.pickNames(kinds2, JobCallService.promptRandom())).isEqualTo(names);
    }

    @Test
    @DisplayName("다른 작업은 값이 갈릴 수 있다(작업 id 로 정한다)")
    void differentJobsDiffer() {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < 40; i++) {
            new JobCallService("job-" + i, calls.repo, BatchTestKit.JSON).bind();
            seen.add(NotesFormatService.pick(JobCallService.promptRandom()));
        }
        assertThat(seen.size()).isGreaterThan(1);
    }

    @Test
    @DisplayName("같은 작업을 두 번 돌리면 두 번째는 모델 호출이 0번이다(저장된 호출 재사용)")
    void secondRunReusesSavedCalls() {
        var ai1 = new TaskPipelineServiceTest.StageAi().add(ReviewResultDto.class, new ReviewResultDto(List.of()));
        StageCallService first = startRun("job-r", ai1);
        first.call(Stage.REVIEW, "sys", "입력", ReviewResultDto.class);
        assertThat(ai1.order).hasSize(1);
        JobCallService.unbind();

        var ai2 = new TaskPipelineServiceTest.StageAi();
        StageCallService second = startRun("job-r", ai2);
        second.call(Stage.REVIEW, "sys", "입력", ReviewResultDto.class);
        assertThat(ai2.order).isEmpty();
        assertThat(JobCallService.current().reusedCount()).isEqualTo(1);
    }
}
