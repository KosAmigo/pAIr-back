package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.service.LiveSessionGateService;
import com.pair.domain.taskgen.entity.TaskGenJob;
import com.pair.domain.taskgen.repository.TaskGenCallRepository;
import com.pair.domain.taskgen.repository.TaskGenJobRepository;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.storage.TaskFileStorageGuard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

/** 실전 회차 때 워커가 새 작업을 집지 않는다(pair.run.mode=remote 일 때만). 회차 판정은 배포 게이트(LiveSessionGateService)를 그대로 쓴다 */
class TaskGenExamPauseTest {

    private final TaskGenJobRepository repo = mock(TaskGenJobRepository.class);
    private final LiveSessionGateService gate = mock(LiveSessionGateService.class);

    private TaskGenJobService service(String runMode, boolean pauseEnabled) {
        return new TaskGenJobService(mock(DevTaskGeneratorService.class), mock(BizTaskGeneratorService.class), new TaskGenProperties(null, 2, null, null, null),
                new TaskFileStorageGuard("s3", "jdbc:h2:mem:x"), repo, mock(TaskGenCallRepository.class), new ObjectMapper(), mock(BatchCallService.class),
                "env", true, gate, runMode, pauseEnabled, new TaskGenCapacityService(2, 0, 2, () -> 1.0));
    }

    private void picked() {
        verify(repo).findByEnvAndStatusOrderByCreatedAtAsc(any(), any(), any(Pageable.class));
    }

    private void notPicked() {
        verify(repo, never()).findByEnvAndStatusOrderByCreatedAtAsc(any(), any(), any(Pageable.class));
    }

    @Test
    @DisplayName("회차가 진행 중이면(또는 70분 안에 시작하면) 게이트가 blocked 라서 워커가 새 작업을 집지 않는다")
    void blockedMeansNoPick() {
        when(gate.gate(70)).thenReturn(new LiveSessionGateService.Gate(1, 0, 0, true, 70));
        service("remote", true).tick();
        notPicked();
        verify(gate).gate(TaskGenJobService.EXAM_PAUSE_MINUTES);
    }

    @Test
    @DisplayName("진행 중 회차가 없고 70분 안에 시작하는 회차도 없으면 평소처럼 집는다")
    void clearMeansPick() {
        when(gate.gate(70)).thenReturn(new LiveSessionGateService.Gate(0, 0, 0, false, 70));
        service("remote", true).tick();
        picked();
    }

    @Test
    @DisplayName("docker 모드(개발용 컴퓨터)는 회차가 있어도 집고 게이트를 보지도 않는다")
    void dockerModeIgnoresExams() {
        when(gate.gate(70)).thenReturn(new LiveSessionGateService.Gate(3, 0, 0, true, 70));
        service("docker", true).tick();
        picked();
        verify(gate, never()).gate(any());
    }

    @Test
    @DisplayName("pause-during-exams=false 면 remote 여도 회차와 상관없이 집는다")
    void switchOff() {
        service("remote", false).tick();
        picked();
        verify(gate, never()).gate(any());
    }

    @Test
    @DisplayName("미루는 동안 대기 작업 상태에 이유 문구가 실리고, 회차가 없으면 null")
    void reasonShownInStatus() {
        TaskGenJob job = mock(TaskGenJob.class);
        when(job.getId()).thenReturn("j1");
        when(job.getStatus()).thenReturn(TaskGenJob.QUEUED);
        when(job.getEnv()).thenReturn("env");
        when(job.getMode()).thenReturn(TaskGenJob.NOW);
        when(repo.findById("j1")).thenReturn(java.util.Optional.of(job));
        when(gate.gate(70)).thenReturn(new LiveSessionGateService.Gate(1, 0, 0, true, 70));
        assertThat(service("remote", true).status("j1").waitingReason()).isEqualTo("실전 회차 진행 중이라 끝나면 시작해요");
        when(gate.gate(70)).thenReturn(new LiveSessionGateService.Gate(0, 0, 0, false, 70));
        assertThat(service("remote", true).status("j1").waitingReason()).isNull();
    }
}
