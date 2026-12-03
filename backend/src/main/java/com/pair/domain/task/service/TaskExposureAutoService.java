package com.pair.domain.task.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.pair.domain.task.entity.Task;
import com.pair.domain.task.service.TaskConsoleService.TaskSummary;
import com.pair.domain.taskgen.dto.TaskGenAutoRequest;
import com.pair.domain.taskgen.entity.TaskGenJob;
import com.pair.domain.taskgen.service.TaskAutoService;
import com.pair.domain.taskgen.service.TaskGenJobService;
import com.pair.global.config.ExamProperties;
import com.pair.global.config.TaskGenProperties;

/**
 * 하루 한 번 과제 노출을 시스템이 알아서 관리한다.
 * 1) 교체 필요(HIGH, 5곳 이상)인 공개 과제를 숨긴다. 숨김은 새 회차 후보에서만 빠지고, 이미 회차에 넣은 과제는 그 회차에서 그대로 쓰인다.
 * 2) 칸(직군 x 시간)마다 회차에 쓸 수 있는(공개, LIVE, 노출 LOW) 과제가 목표보다 적으면 모자란 만큼 생성 작업을 대기열에 넣는다.
 *    이미 그 칸에 대기·진행 중인 생성 작업은 뺀다. 하루 상한이 있다. 새 과제는 검수 대기(숨김)로 저장되고 공개는 사람이 한다.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TaskExposureAutoService {

    static final List<Integer> MINUTES = List.of(20, 40, 60);
    static final List<String> TRACKS = List.of("DEV", "BIZ");

    /** 칸: 직군(DEV/BIZ) x 제한 시간. 형식(CODE/DOC)은 직군으로 정해진다 */
    public record Slot(String track, int minutes) {}

    /** 한 번 돈 결과: hidden 숨긴 기준 과제 code, queued 칸마다 대기열에 넣은 작업 수 */
    public record Result(List<String> hidden, Map<Slot, Integer> queued) {}

    private final TaskConsoleService console;
    private final TaskAutoService auto;
    private final TaskGenJobService jobs;
    private final TaskGenProperties taskGen;
    private final ExamProperties props;

    @Scheduled(cron = "${pair.exam.task-exposure.auto.cron:0 30 4 * * *}")
    @SchedulerLock(name = "taskExposureAuto", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    public void runDaily() {
        if (!props.taskExposure().auto().enabled()) return;
        try {
            Result r = run();
            log.info("과제 노출 자동 관리: 숨김 {}개, 생성 작업 {}개 넣음", r.hidden().size(), r.queued().values().stream().mapToInt(Integer::intValue).sum());
        } catch (RuntimeException e) {
            log.error("과제 노출 자동 관리 실패", e);
        }
    }

    /** 교체와 보충을 한 번 한다(켜짐 여부는 보지 않는다) */
    public Result run() {
        List<String> hidden = hideHigh();
        return new Result(hidden, refill());
    }

    /** 공개(OPEN) 상태인 기준 과제 중 노출이 HIGH 인 것을 숨긴다(언어판도 함께). 숨긴 code 목록 */
    public List<String> hideHigh() {
        List<String> hidden = new ArrayList<>();
        for (TaskSummary t : console.list(null)) {
            if (t.status() != Task.Status.OPEN || t.exposure() != TaskExposureService.Level.HIGH) continue;
            console.changeStatus(t.id(), Task.Status.HIDDEN);
            log.info("노출 {}곳 이상 자동 교체: 과제 {} 숨김", t.exposureCompanies(), t.id());
            hidden.add(t.id());
        }
        return hidden;
    }

    /** 칸마다 모자란 만큼 생성 작업을 넣는다. 생성이 꺼진 서버, 시스템 관리자 계정이 없을 때는 넣지 않는다 */
    public Map<Slot, Integer> refill() {
        var cfg = props.taskExposure().auto();
        if (!taskGen.generationEnabled()) return Map.of();
        if (cfg.systemAdminId() <= 0) {
            log.warn("pair.exam.task-exposure.auto.system-admin-id 가 없어 과제 보충을 건너뜁니다");
            return Map.of();
        }
        Map<Slot, Integer> usable = new LinkedHashMap<>();
        for (String track : TRACKS) for (int m : MINUTES) usable.put(new Slot(track, m), 0);
        for (TaskSummary t : console.list(null)) {
            if (t.status() != Task.Status.OPEN || t.usage() != Task.Usage.LIVE || t.exposure() != TaskExposureService.Level.LOW) continue;
            usable.computeIfPresent(slotOf(t), (k, n) -> n + 1);
        }
        Map<Slot, Integer> pending = new LinkedHashMap<>();
        for (TaskGenJobService.JobStatus j : jobs.active()) {
            if (j.status() != TaskGenJobService.State.QUEUED && j.status() != TaskGenJobService.State.RUNNING) continue;
            if (!"LIVE".equals(j.usage()) || j.track() == null || j.minutes() == null) continue;
            pending.merge(new Slot(j.track(), j.minutes()), 1, Integer::sum);
        }
        Map<Slot, Integer> plan = plan(usable, pending, cfg.poolTarget(), cfg.dailyGenerateCap());
        Map<Slot, Integer> queued = new LinkedHashMap<>();
        plan.forEach((slot, n) -> {
            try {
                auto.start(new TaskGenAutoRequest(slot.track(), slot.minutes(), "LIVE", n, TaskGenJob.BATCH, null, null), cfg.systemAdminId());
                queued.put(slot, n);
            } catch (RuntimeException e) {
                log.warn("과제 보충 작업을 넣지 못했습니다({} {}분 {}개): {}", slot.track(), slot.minutes(), n, e.getMessage());
            }
        });
        return queued;
    }

    /**
     * 칸마다 넣을 작업 수. 모자란 수 = 목표 - 쓸 수 있는 과제 - 대기·진행 중인 작업. 칸 순서대로 하루 상한(cap)까지만 채운다
     */
    public static Map<Slot, Integer> plan(Map<Slot, Integer> usable, Map<Slot, Integer> pending, int target, int cap) {
        Map<Slot, Integer> out = new LinkedHashMap<>();
        int left = cap;
        for (var e : usable.entrySet()) {
            int need = target - e.getValue() - pending.getOrDefault(e.getKey(), 0);
            int n = Math.min(need, left);
            if (n <= 0) continue;
            out.put(e.getKey(), n);
            left -= n;
        }
        return out;
    }

    private static Slot slotOf(TaskSummary t) {
        return new Slot("DEV".equalsIgnoreCase(t.track()) ? "DEV" : "BIZ", t.minutes());
    }
}
