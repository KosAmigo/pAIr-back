package com.pair.domain.task.service;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.scoring.service.TaskChunkIndexService;
import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import com.pair.global.error.ConflictException;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;

/**
 * 관리자 과제 콘솔: 과제 목록, 검수 뒤 공개(HIDDEN 에서 OPEN), 다시 숨기기.
 * 목록·상태는 ERD tasks 테이블, 과제 내용(정의·파일)은 TaskDefRepository 가 맡는다.
 */
@Service
@RequiredArgsConstructor
public class TaskConsoleService {

    /**
     * id: 과제 code. type: dev | biz (응시 화면 TaskDefDto.type 과 같은 값).
     * track: DEV/BIZ. generated: AI 가 만든 과제(_gen/report.json 있음). checksOk: 그 확인 검사가 모두 통과했는지(report 가 없으면 null).
     * competencies: 이 과제가 특히 보는 역량 key(settings.competencies, 없으면 빈 목록).
     * usage: SELF 자가진단 / LIVE 기업 실전(회차에 거는 과제). parentId: 실전 복사본이면 원본 code
     */
    public record TaskSummary(String id, String type, String title, int minutes, Task.Usage usage, String parentId,
            Task.Status status, Instant publishedAt, Instant updatedAt, String track, String difficulty, String category,
            String summary, Instant createdAt, boolean generated, Boolean checksOk, List<String> competencies) {}

    private final TaskRepository records;
    private final TaskCatalogService catalog;
    private final Clock clock;
    private final TaskFileRepository files;
    private final ObjectMapper json;
    private final TaskChunkIndexService chunkIndex;

    @Transactional(readOnly = true)
    public List<TaskSummary> list() {
        List<Task> all = records.findAllByOrderByIdAsc();
        var codes = catalog.codes(all.stream().map(Task::getParentTaskId).filter(java.util.Objects::nonNull).toList());
        Map<Long, Boolean> reports = new HashMap<>(); // 과제 id → checksOk. 키가 있으면 AI 생성 과제(값은 null 일 수 있음)
        for (TaskFile f : files.findByPath(GeneratedTaskRepository.REPORT_PATH)) reports.put(f.getTaskId(), checksOk(f.getContent()));
        return all.stream().map(t -> summary(t, t.getParentTaskId() == null ? null : codes.get(t.getParentTaskId()), reports, competenciesOf(t))).toList();
    }

    /** 검수 전(HIDDEN)인 원본 과제만 용도를 바꿀 수 있다. 공개 뒤에는 응시 기록이 용도에 묶인다 */
    @Transactional
    public TaskSummary changeUsage(String code, Task.Usage usage) {
        Task t = catalog.require(code); // 없는 과제면 404
        if (t.getParentTaskId() != null) throw new ConflictException("실전 복사본은 용도를 바꿀 수 없습니다.");
        if (t.getStatus() != Task.Status.HIDDEN) {
            throw new ConflictException("공개한 과제는 용도를 바꿀 수 없습니다. 복제해서 새로 만드세요.");
        }
        t.changeUsage(usage, clock.instant());
        return summary(t);
    }

    private Boolean checksOk(String content) {
        try {
            JsonNode checks = json.readTree(content).get("checks");
            if (checks == null || !checks.isArray() || checks.isEmpty()) return null;
            // 경고(level warn)는 실패로 세지 않는다. level 이 없는 예전 결과는 실패로 본다
            for (JsonNode c : checks) if (!c.path("ok").asBoolean(false) && !"warn".equals(c.path("level").asText())) return false;
            return true;
        } catch (Exception e) {
            return null;
        }
    }

    @Transactional(readOnly = true)
    public TaskSummary get(String code) {
        return summary(catalog.require(code));
    }

    /**
     * 공개(OPEN)·숨김(HIDDEN)을 바꾼다. 기준 과제를 바꾸면 같은 base_task_id 로 묶인 언어판도 같이 바뀐다(공개 묶음).
     * 언어판만 따로 숨기는 것은 언제나 되고, 언어판을 공개하는 것은 기준 과제가 공개일 때만 된다
     */
    @Transactional
    public TaskSummary changeStatus(String code, Task.Status status) {
        Task t = catalog.require(code); // 없는 과제면 404
        if (t.getBaseTaskId() != null && status == Task.Status.OPEN && catalog.require(t.getBaseTaskId()).getStatus() != Task.Status.OPEN) {
            throw new ConflictException("기준 과제가 공개일 때만 다른 언어판을 공개할 수 있어요. 기준 과제를 먼저 공개하세요.");
        }
        apply(t, status);
        if (t.getBaseTaskId() == null) records.findByBaseTaskId(t.getId()).forEach(v -> apply(v, status));
        return summary(t);
    }

    private void apply(Task t, Task.Status status) {
        t.changeStatus(status, clock.instant());
        if (status == Task.Status.OPEN) afterCommit(() -> chunkIndex.indexAsync(t.getCode())); // 자료 조각 임베딩 미리 채우기(실패해도 공개는 그대로)
    }

    /** 회차에 걸 수 있는 과제: 기업 실전(LIVE)용이고 공개(OPEN)여야 한다. 아니면 IllegalArgumentException */
    @Transactional(readOnly = true)
    public List<Task> requireOpenLive(List<String> codes) {
        List<Task> rows = catalog.requireAll(codes); // 없는 과제면 404
        for (Task t : rows) {
            if (t.getUsage() != Task.Usage.LIVE) {
                throw new IllegalArgumentException("기업 실전용(LIVE) 과제만 회차에 넣을 수 있습니다: " + t.getCode());
            }
            if (t.getStatus() != Task.Status.OPEN) {
                throw new IllegalArgumentException("공개(OPEN)하지 않은 과제는 회차에 넣을 수 없습니다: " + t.getCode());
            }
        }
        return rows;
    }

    static void afterCommit(Runnable r) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            r.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                r.run();
            }
        });
    }

    private TaskSummary summary(Task t) {
        String parent = t.getParentTaskId() == null ? null : catalog.require(t.getParentTaskId()).getCode();
        Map<Long, Boolean> reports = new HashMap<>();
        files.findByTaskIdAndPath(t.getId(), GeneratedTaskRepository.REPORT_PATH).ifPresent(f -> reports.put(t.getId(), checksOk(f.getContent())));
        return summary(t, parent, reports, competenciesOf(t));
    }

    private List<String> competenciesOf(Task t) {
        if (t.getSettings() == null) return List.of();
        try {
            JsonNode arr = json.readTree(t.getSettings()).get("competencies");
            if (arr == null || !arr.isArray()) return List.of();
            List<String> out = new java.util.ArrayList<>();
            for (JsonNode n : arr) if (n.isTextual()) out.add(n.asText());
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    private static TaskSummary summary(Task t, String parentCode, Map<Long, Boolean> reports, List<String> competencies) {
        return new TaskSummary(t.getCode(), t.getTrack().toLowerCase(), t.getTitle(), t.getTimeLimitMin(), t.getUsage(), parentCode,
                t.getStatus(), t.getPublishedAt(), t.getUpdatedAt(), t.getTrack(), t.getDifficulty(), t.getCategory(), t.getSummary(),
                t.getCreatedAt(), reports.containsKey(t.getId()), reports.get(t.getId()), competencies);
    }
}
