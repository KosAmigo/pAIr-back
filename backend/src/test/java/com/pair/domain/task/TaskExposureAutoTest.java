package com.pair.domain.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

import com.pair.domain.task.entity.Task;
import com.pair.domain.task.service.TaskConsoleService;
import com.pair.domain.task.service.TaskConsoleService.TaskSummary;
import com.pair.domain.task.service.TaskExposureAutoService;
import com.pair.domain.task.service.TaskExposureAutoService.Slot;
import com.pair.domain.task.service.TaskExposureService.Level;
import com.pair.domain.taskgen.dto.TaskGenAutoRequest;
import com.pair.domain.taskgen.service.TaskAutoService;
import com.pair.domain.taskgen.service.TaskGenJobService;
import com.pair.global.config.ExamProperties;
import com.pair.global.config.TaskGenProperties;

class TaskExposureAutoTest {

    private static final Slot DEV20 = new Slot("DEV", 20);
    private static final Slot DEV40 = new Slot("DEV", 40);
    private static final Slot BIZ20 = new Slot("BIZ", 20);

    private final TaskConsoleService console = mock(TaskConsoleService.class);
    private final TaskAutoService auto = mock(TaskAutoService.class);
    private final TaskGenJobService jobs = mock(TaskGenJobService.class);
    private final TaskGenProperties taskGen = mock(TaskGenProperties.class);

    private TaskExposureAutoService service(boolean enabled, long adminId) {
        var cfg = new ExamProperties.Auto(enabled, null, 5, 6, adminId);
        var props = new ExamProperties(null, null, 0, 0, 0, 0, false, new ExamProperties.TaskExposure(3, 5, cfg));
        when(taskGen.generationEnabled()).thenReturn(true);
        return new TaskExposureAutoService(console, auto, jobs, taskGen, props);
    }

    private static TaskSummary task(String code, String track, int minutes, Task.Status status, Level level, int companies) {
        return new TaskSummary(code, track.toLowerCase(), code, minutes, Task.Usage.LIVE, null, status, null, null, track, "쉬움", null, null,
                null, false, null, List.of(), List.of(), List.of(), "DEV".equals(track) ? Task.Format.CODE : Task.Format.DOC, 0, false, level, companies);
    }

    private static TaskGenJobService.JobStatus job(TaskGenJobService.State state, String track, int minutes, String usage) {
        var j = mock(TaskGenJobService.JobStatus.class);
        when(j.status()).thenReturn(state);
        when(j.track()).thenReturn(track);
        when(j.minutes()).thenReturn(minutes);
        when(j.usage()).thenReturn(usage);
        return j;
    }

    @Test
    @DisplayName("HIGH 이면서 공개인 과제만 숨긴다. WARN, LOW, 이미 숨김은 그대로")
    void hidesOnlyOpenHigh() {
        when(console.list(null)).thenReturn(List.of(
                task("high-open", "DEV", 20, Task.Status.OPEN, Level.HIGH, 6),
                task("warn-open", "DEV", 20, Task.Status.OPEN, Level.WARN, 3),
                task("low-open", "DEV", 20, Task.Status.OPEN, Level.LOW, 0),
                task("high-hidden", "DEV", 20, Task.Status.HIDDEN, Level.HIGH, 5),
                task("high-closed", "DEV", 20, Task.Status.CLOSED, Level.HIGH, 5)));

        List<String> hidden = service(true, 1).hideHigh();

        assertThat(hidden).containsExactly("high-open");
        verify(console).changeStatus("high-open", Task.Status.HIDDEN);
        verify(console, never()).changeStatus("warn-open", Task.Status.HIDDEN);
        verify(console, never()).changeStatus("low-open", Task.Status.HIDDEN);
        verify(console, never()).changeStatus("high-hidden", Task.Status.HIDDEN);
        verify(console, never()).changeStatus("high-closed", Task.Status.HIDDEN);
    }

    @Test
    @DisplayName("보충 개수: 목표 - 쓸 수 있는 과제 - 대기 작업, 칸 순서대로 하루 상한까지")
    void planCounts() {
        Map<Slot, Integer> usable = new LinkedHashMap<>();
        usable.put(DEV20, 5);   // 충분
        usable.put(DEV40, 2);   // 3 모자람, 대기 1 -> 2
        usable.put(BIZ20, 0);   // 5 모자람
        Map<Slot, Integer> pending = Map.of(DEV40, 1);

        assertThat(TaskExposureAutoService.plan(usable, pending, 5, 6)).containsExactly(Map.entry(DEV40, 2), Map.entry(BIZ20, 4));
        assertThat(TaskExposureAutoService.plan(usable, pending, 5, 100)).containsExactly(Map.entry(DEV40, 2), Map.entry(BIZ20, 5));
        assertThat(TaskExposureAutoService.plan(usable, Map.of(DEV40, 3, BIZ20, 5), 5, 6)).isEmpty();
    }

    @Test
    @DisplayName("보충: 칸마다 LIVE BATCH 자동 생성 요청을 만든다. 숨김, WARN, SELF 과제와 끝난 작업은 세지 않는다")
    void refillQueuesMissing() {
        when(console.list(null)).thenReturn(List.of(
                task("d20-a", "DEV", 20, Task.Status.OPEN, Level.LOW, 0),
                task("d20-b", "DEV", 20, Task.Status.OPEN, Level.LOW, 1),
                task("d20-warn", "DEV", 20, Task.Status.OPEN, Level.WARN, 3),
                task("d20-hidden", "DEV", 20, Task.Status.HIDDEN, Level.LOW, 0),
                task("b20-a", "BIZ", 20, Task.Status.OPEN, Level.LOW, 0)));
        var queuedLive = job(TaskGenJobService.State.QUEUED, "DEV", 20, "LIVE");
        var runningLive = job(TaskGenJobService.State.RUNNING, "DEV", 20, "LIVE");
        var doneLive = job(TaskGenJobService.State.DONE, "DEV", 20, "LIVE");
        var queuedSelf = job(TaskGenJobService.State.QUEUED, "DEV", 20, "SELF");
        when(jobs.active()).thenReturn(List.of(queuedLive, runningLive, doneLive, queuedSelf));

        Map<Slot, Integer> queued = service(true, 9).refill();

        // DEV 20: 5 - 2 - 2(대기·진행) = 1, 다음 칸 DEV 40 은 5 모자라지만 상한 6 에서 남은 5개만
        assertThat(queued.get(DEV20)).isEqualTo(1);
        assertThat(queued.get(DEV40)).isEqualTo(5);
        assertThat(queued).doesNotContainKey(BIZ20);
        ArgumentCaptor<TaskGenAutoRequest> req = ArgumentCaptor.forClass(TaskGenAutoRequest.class);
        verify(auto, org.mockito.Mockito.times(queued.size())).start(req.capture(), org.mockito.ArgumentMatchers.eq(9L));
        TaskGenAutoRequest first = req.getAllValues().getFirst();
        assertThat(first.track()).isEqualTo("DEV");
        assertThat(first.minutes()).isEqualTo(20);
        assertThat(first.usage()).isEqualTo("LIVE");
        assertThat(first.mode()).isEqualTo("BATCH");
        assertThat(first.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("pair.taskgen.enabled=false 면 보충하지 않는다. 시스템 관리자 계정이 없어도 안 한다")
    void refillSkipped() {
        var svc = service(true, 9);
        when(taskGen.generationEnabled()).thenReturn(false);
        assertThat(svc.refill()).isEmpty();

        assertThat(service(true, 0).refill()).isEmpty();
        verify(auto, never()).start(any(), anyLong());
    }

    @Test
    @DisplayName("auto.enabled=false 면 예약 작업이 아무것도 하지 않는다")
    void disabledDoesNothing() {
        service(false, 9).runDaily();

        verifyNoInteractions(console, auto, jobs);
    }

    @Test
    @DisplayName("예약 작업에는 @SchedulerLock 이 있다")
    void hasSchedulerLock() throws Exception {
        assertThat(TaskExposureAutoService.class.getMethod("runDaily").isAnnotationPresent(SchedulerLock.class)).isTrue();
    }
}
