package com.pair.domain.task.service;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.task.dto.TaskExposureResponse;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.service.TaskConsoleService.TaskSummary;
import com.pair.global.config.ExamProperties;

/** 관리자용 과제 교체 목록: 많이 쓰인 과제와, 같은 칸에 아직 안 쓰인 과제가 얼마나 남았는지 */
@Service
@RequiredArgsConstructor
public class TaskExposureReportService {

    private final TaskConsoleService console;
    private final TaskCatalogService catalog;
    private final TaskExposureService exposures;
    private final ExamProperties props;

    @Transactional(readOnly = true)
    public TaskExposureResponse report() {
        List<TaskSummary> all = console.list(null);
        Map<Long, TaskExposureService.Exposure> byBase = exposures.byBaseTask(null);
        List<TaskSummary> fresh = all.stream().filter(TaskExposureReportService::usable)
                .filter(t -> t.exposure() == TaskExposureService.Level.LOW).toList();
        List<TaskExposureResponse.Item> items = all.stream()
                .filter(t -> t.exposure() != TaskExposureService.Level.LOW)
                .sorted(Comparator.comparingInt(TaskSummary::exposureCompanies).reversed().thenComparing(TaskSummary::id))
                .map(t -> new TaskExposureResponse.Item(t.id(), t.title(), t.track(), t.format(), t.minutes(), t.exposure(),
                        t.exposureCompanies(), byBase.get(catalog.require(t.id()).getId()).lastUsedAt(), t.status(), (int) fresh.stream().filter(f -> sameSlot(f, t)).count()))
                .toList();
        var limits = props.taskExposure();
        return new TaskExposureResponse(limits.warnCompanies(), limits.highCompanies(), items);
    }

    private static boolean usable(TaskSummary t) {
        return t.status() == Task.Status.OPEN && t.usage() == Task.Usage.LIVE;
    }

    private static boolean sameSlot(TaskSummary a, TaskSummary b) {
        return a.format() == b.format() && a.minutes() == b.minutes() && a.track().equalsIgnoreCase(b.track());
    }
}
