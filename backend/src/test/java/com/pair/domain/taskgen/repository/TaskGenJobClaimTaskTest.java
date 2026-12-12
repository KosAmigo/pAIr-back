package com.pair.domain.taskgen.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.entity.TaskGenJob;
import com.pair.domain.taskgen.service.JobCallService;
import com.pair.global.config.ExamIntegrationTest;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** 과제 저장 트랜잭션 안에서 작업에 과제 code 를 묶는 조건부 갱신: 한 번만 성공하고, 내 작업이 아니면 실패한다 */
class TaskGenJobClaimTaskTest extends ExamIntegrationTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    @Autowired TaskGenJobRepository jobs;

    @BeforeEach
    void clean() {
        jobs.deleteAll();
    }

    private void running(String id, String worker) {
        jobs.save(new TaskGenJob(id, null, "claim-env", TaskGenJob.NOW, null, "{}", 1L, T0));
        assertThat(jobs.claim(id, worker, T0)).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 작업에 과제를 두 번 묶으려 하면 두 번째는 실패한다(재시도가 중복 과제를 저장하지 못함)")
    void secondClaimFails() {
        running("claim-1", "w1");

        assertThat(jobs.claimTask("claim-1", "w1", "T-100")).isEqualTo(1);
        assertThat(jobs.claimTask("claim-1", "w1", "T-100-2")).isZero();
        assertThat(jobs.findById("claim-1").orElseThrow().getTaskCode()).isEqualTo("T-100");
    }

    @Test
    @DisplayName("다른 워커가 잡은 작업, 대기 중인 작업에는 묶지 못한다")
    void otherWorkerOrQueuedFails() {
        running("claim-2", "w2");
        jobs.save(new TaskGenJob("claim-3", null, "claim-env", TaskGenJob.NOW, null, "{}", 1L, T0));

        assertThat(jobs.claimTask("claim-2", "w1", "T-200")).isZero();
        assertThat(jobs.claimTask("claim-3", "w1", "T-300")).isZero();
    }

    @Test
    @DisplayName("작업 호출 기록기는 묶는 동작을 정하지 않으면 항상 성공하고, 정하면 그 결과를 따른다")
    void callRecorderDelegates() {
        var rec = new JobCallService("j", null, null);
        assertThat(rec.claimTask("T-1")).isTrue();
        rec.claimTaskWith(code -> false);
        assertThat(rec.claimTask("T-1")).isFalse();
    }
}
