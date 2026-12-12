package com.pair.domain.taskgen.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.entity.TaskGenJob;
import com.pair.global.config.ExamIntegrationTest;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** heartbeat 는 이 프로세스가 실제로 돌리는 작업에만 갱신한다. 스레드가 죽은 작업은 갱신되지 않아 끊긴 작업으로 되돌려진다 */
class TaskGenJobHeartbeatTest extends ExamIntegrationTest {

    private static final String ENV = "hb-env";
    private static final Instant OLD = Instant.parse("2026-01-01T00:00:00Z");

    @Autowired TaskGenJobRepository jobs;

    @BeforeEach
    void clean() {
        jobs.deleteAll();
    }

    private void running(String id, String worker) {
        jobs.save(new TaskGenJob(id, null, ENV, TaskGenJob.NOW, null, "{}", 1L, OLD));
        assertThat(jobs.claim(id, worker, OLD)).isEqualTo(1);
    }

    @Test
    @DisplayName("살아 있다고 알려 준 작업만 heartbeat 가 갱신되고, 죽은 작업은 같은 서버 것이어도 끊긴 채로 남아 대기로 되돌려진다")
    void onlyLiveJobsAreBeaten() {
        running("hb-live", "w1");
        running("hb-dead", "w1");
        Instant now = Instant.parse("2026-01-01T01:00:00Z");

        jobs.heartbeatJobs("w1", Set.of("hb-live"), now);

        assertThat(jobs.findById("hb-live").orElseThrow().getHeartbeatAt()).isEqualTo(now);
        assertThat(jobs.findById("hb-dead").orElseThrow().getHeartbeatAt()).isEqualTo(OLD);
        assertThat(jobs.requeueStale(ENV, now.minusSeconds(600))).isEqualTo(1);
        assertThat(jobs.findById("hb-dead").orElseThrow().getStatus()).isEqualTo(TaskGenJob.QUEUED);
        assertThat(jobs.findById("hb-live").orElseThrow().getStatus()).isEqualTo(TaskGenJob.RUNNING);
    }

    @Test
    @DisplayName("다른 서버가 잡은 작업은 건드리지 않는다")
    void otherWorkersJobsUntouched() {
        running("hb-other", "w2");

        jobs.heartbeatJobs("w1", Set.of("hb-other"), Instant.parse("2026-01-01T01:00:00Z"));

        assertThat(jobs.findById("hb-other").orElseThrow().getHeartbeatAt()).isEqualTo(OLD);
    }
}
