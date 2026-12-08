package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.service.LiveSessionGateService;
import com.pair.domain.taskgen.entity.TaskGenJob;
import com.pair.domain.taskgen.repository.TaskGenCallRepository;
import com.pair.domain.taskgen.repository.TaskGenJobRepository;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.storage.TaskFileStorageGuard;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

/** 새 생성 작업을 집는 조건: 최대치 미만, 힙 여유 기준 이상, 회차 중 아님. 힙은 값을 끼워 넣어 실제 메모리에 기대지 않는다 */
class TaskGenCapacityTest {

    private final TaskGenJobRepository repo = mock(TaskGenJobRepository.class);
    private final LiveSessionGateService gate = mock(LiveSessionGateService.class);

    private TaskGenJobService service(TaskGenCapacityService capacity) {
        return new TaskGenJobService(mock(DevTaskGeneratorService.class), mock(BizTaskGeneratorService.class), new TaskGenProperties(null, 30, null, null, null),
                new TaskFileStorageGuard("s3", "jdbc:h2:mem:x"), repo, mock(TaskGenCallRepository.class), new ObjectMapper(), mock(BatchCallService.class),
                "env", true, gate, "remote", true, capacity);
    }

    private void queued(int count) {
        List<TaskGenJob> list = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++) {
            TaskGenJob j = mock(TaskGenJob.class);
            when(j.getId()).thenReturn("j" + i);
            list.add(j);
        }
        when(repo.findByEnvAndStatusOrderByCreatedAtAsc(eq("env"), eq(TaskGenJob.QUEUED), any(Pageable.class)))
                .thenAnswer(inv -> list.stream().limit(inv.<Pageable>getArgument(2).getPageSize()).toList()); // 진짜 저장소처럼 페이지 크기만큼만 돌려준다
        when(repo.claim(anyString(), anyString(), any(Instant.class))).thenReturn(1);
    }

    private void running(long n) {
        when(repo.countByEnvAndStatus("env", TaskGenJob.RUNNING)).thenReturn(n);
    }

    private void noExam() {
        when(gate.gate(70)).thenReturn(new LiveSessionGateService.Gate(0, 0, 0, false, 70));
    }

    @Test
    @DisplayName("정상: 최대치 미만이고 힙이 넉넉하면 한 tick 에 perTick 개까지만 집는다")
    void picksUpToPerTick() {
        noExam();
        running(5);
        queued(3);
        service(new TaskGenCapacityService(30, 0.25, 2, () -> 0.8)).tick();
        verify(repo, times(2)).claim(anyString(), anyString(), any(Instant.class));
    }

    @Test
    @DisplayName("최대치에 도달하면 대기 작업을 조회하지도 않는다")
    void atMaxPicksNothing() {
        noExam();
        running(30);
        queued(3);
        service(new TaskGenCapacityService(30, 0.25, 2, () -> 0.8)).tick();
        verify(repo, never()).claim(anyString(), anyString(), any(Instant.class));
    }

    @Test
    @DisplayName("최대치까지 자리가 하나뿐이면 하나만 집는다")
    void picksOnlyRemainingSlot() {
        noExam();
        running(29);
        queued(3);
        service(new TaskGenCapacityService(30, 0.25, 3, () -> 0.8)).tick();
        verify(repo, times(1)).claim(anyString(), anyString(), any(Instant.class));
    }

    @Test
    @DisplayName("힙 여유가 기준 미만이면 자리가 있어도 집지 않는다")
    void lowHeapPicksNothing() {
        noExam();
        running(5);
        queued(3);
        service(new TaskGenCapacityService(30, 0.25, 2, () -> 0.1)).tick();
        verify(repo, never()).claim(anyString(), anyString(), any(Instant.class));
    }

    @Test
    @DisplayName("집는 도중 힙이 기준 아래로 내려가면 거기서 멈춘다")
    void stopsWhenHeapDropsMidTick() {
        noExam();
        running(5);
        queued(3);
        double[] ratios = {0.5, 0.1};
        int[] calls = {0};
        service(new TaskGenCapacityService(30, 0.25, 3, () -> ratios[Math.min(calls[0]++, 1)])).tick();
        verify(repo, times(1)).claim(anyString(), anyString(), any(Instant.class));
    }

    @Test
    @DisplayName("실전 회차 중이면 최대치와 힙이 괜찮아도 집지 않는다")
    void examPausePicksNothing() {
        when(gate.gate(70)).thenReturn(new LiveSessionGateService.Gate(1, 0, 0, true, 70));
        running(0);
        queued(3);
        service(new TaskGenCapacityService(30, 0.25, 2, () -> 0.9)).tick();
        verify(repo, never()).claim(anyString(), anyString(), any(Instant.class));
    }

    @Test
    @DisplayName("최대치를 바꾸면 바로 다음 판단부터 반영되고, 범위 밖 값은 거절한다")
    void maxCanBeChanged() {
        TaskGenCapacityService c = new TaskGenCapacityService(10, 0.25, 2, () -> 0.9);
        assertThat(c.mayPickOne(10)).isFalse();
        c.setMax(12);
        assertThat(c.mayPickOne(10)).isTrue();
        assertThatThrownBy(() -> c.setMax(0)).isInstanceOf(com.pair.global.error.BadRequestException.class);
        assertThatThrownBy(() -> c.setMax(TaskGenCapacityService.MAX_LIMIT + 1)).isInstanceOf(com.pair.global.error.BadRequestException.class);
        assertThat(c.max()).isEqualTo(12);
    }

    @Test
    @DisplayName("힙 기준 경계: 기준과 같으면 집고 조금이라도 낮으면 안 집는다")
    void heapBoundary() {
        assertThat(new TaskGenCapacityService(10, 0.25, 2, () -> 0.25).mayPickOne(0)).isTrue();
        assertThat(new TaskGenCapacityService(10, 0.25, 2, () -> 0.2499).mayPickOne(0)).isFalse();
    }

    @Test
    @DisplayName("실제 JVM 힙 여유 비율은 0~1 사이다")
    void jvmRatioInRange() {
        assertThat(TaskGenCapacityService.jvmFreeHeapRatio()).isBetween(0.0, 1.0);
    }
}
