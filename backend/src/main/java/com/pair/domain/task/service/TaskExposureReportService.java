package com.pair.domain.task.service;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.task.dto.TaskExposureResponse;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.service.TaskConsoleService.TaskSummary;
import com.pair.global.config.ExamProperties;

/** 관리자용 과제 교체 목록: 많이 쓰인 과제와, 같은 칸에 아직 안 쓰인 과제가 얼마나 남았는지 */
@Service
@RequiredArgsConstructor
public class TaskExposureReportService {

    private final TaskConsoleService console;
    private final TaskCatalogService catalog;
    private final TaskRepository records;
    private final TaskExposureService exposures;
    private final ExamProperties props;

    @Transactional(readOnly = true)
    public TaskExposureResponse report() {
        List<TaskSummary> all = console.list(null);
        Map<Long, TaskExposureService.Exposure> byBase = exposures.byBaseTask(null);
        List<TaskSummary> fresh = all.stream().filter(TaskExposureReportService::usable)
                .filter(t -> t.exposure() == TaskExposureService.Level.LOW).toList();
        Map<Long, Task> selfCopies = records.findByParentTaskIdIn(all.stream().map(t -> catalog.require(t.id()).getId()).toList()).stream()
                .filter(c -> c.getUsage() == Task.Usage.SELF)
                .collect(java.util.stream.Collectors.toMap(Task::getParentTaskId, c -> c, (a, b) -> a));
        List<TaskExposureResponse.Item> items = all.stream()
                .map(t -> Map.entry(t, catalog.require(t.id())))
                .filter(e -> e.getKey().exposure() != TaskExposureService.Level.LOW || retiredCopy(e.getValue(), selfCopies) != null)
                .sorted(Comparator.comparingInt((Map.Entry<TaskSummary, Task> e) -> e.getKey().exposureCompanies()).reversed()
                        .thenComparing(e -> e.getKey().id()))
                .map(e -> {
                    TaskSummary t = e.getKey();
                    Task copy = retiredCopy(e.getValue(), selfCopies);
                    return new TaskExposureResponse.Item(t.id(), t.title(), t.track(), t.format(), t.minutes(), t.exposure(),
                            t.exposureCompanies(), byBase.getOrDefault(e.getValue().getId(), TaskExposureService.Exposure.NONE).lastUsedAt(), t.status(),
                            (int) fresh.stream().filter(f -> sameSlot(f, t)).count(),
                            copy != null, copy == null ? null : copy.getCreatedAt(), copy == null ? null : copy.getCode());
                })
                .toList();
        var limits = props.taskExposure();
        return new TaskExposureResponse(limits.warnCompanies(), limits.highCompanies(), items);
    }

    /** 은퇴한 실전 과제(숨김 상태, 자가진단 복사본 있음)면 그 복사본, 아니면 null */
    private static Task retiredCopy(Task base, Map<Long, Task> selfCopies) {
        return base.getUsage() == Task.Usage.LIVE && base.getStatus() == Task.Status.HIDDEN ? selfCopies.get(base.getId()) : null;
    }

    private static boolean usable(TaskSummary t) {
        return t.status() == Task.Status.OPEN && t.usage() == Task.Usage.LIVE;
    }

    private static boolean sameSlot(TaskSummary a, TaskSummary b) {
        return a.format() == b.format() && a.minutes() == b.minutes() && a.track().equalsIgnoreCase(b.track());
    }
}
