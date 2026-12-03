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

    /** generated: AI 가 만든 과제(_gen/report.json 있음). checksOk: 확인 검사가 모두 통과했는지(report 가 없으면 null). competencies: settings.competencies, 없으면 빈 목록. languages: 개발 과제의 언어(java|python|cpp, 기준 과제가 먼저), 개발이 아니면 빈 목록. variants: 언어판 code(기준 과제 줄에만). usage: SELF 자가진단 / LIVE 기업 실전. parentId: 실전 복사본이면 원본 code */
    public record TaskSummary(String id, String type, String title, int minutes, Task.Usage usage, String parentId,
            Task.Status status, Instant publishedAt, Instant updatedAt, String track, String difficulty, String category,
            String summary, Instant createdAt, boolean generated, Boolean checksOk, List<String> competencies,
            List<String> languages, List<String> variants,
            Task.Format format, int otherCompanyUses, boolean usedByMyCompany,
            TaskExposureService.Level exposure, int exposureCompanies) {}

    private final TaskRepository records;
    private final TaskCatalogService catalog;
    private final Clock clock;
    private final TaskFileRepository files;
    private final ObjectMapper json;
    private final TaskChunkIndexService chunkIndex;
    private final TaskExposureService exposures;

    /**
     * 기준 과제만 돌려준다. 다른 언어판(base_task_id 있음)은 기준 과제 줄의 languages·variants 로 묶는다.
     * myCompanyId: 노출(otherCompanyUses, usedByMyCompany)을 셀 때 "내 회사". 관리자는 null
     */
    @Transactional(readOnly = true)
    public List<TaskSummary> list(Long myCompanyId) {
        List<Task> all = records.findAllByOrderByIdAsc();
        Map<Long, TaskExposureService.Exposure> exposure = exposures.byBaseTask(myCompanyId);
        var codes = catalog.codes(all.stream().map(Task::getParentTaskId).filter(java.util.Objects::nonNull).toList());
        Map<Long, Boolean> reports = new HashMap<>();  // 키가 있으면 AI 생성 과제(값은 null 일 수 있음)
        for (TaskFile f : files.findByPath(GeneratedTaskRepository.REPORT_PATH)) reports.put(f.getTaskId(), checksOk(f.getContent()));
        Map<Long, List<Task>> variants = all.stream().filter(t -> t.getBaseTaskId() != null)
                .collect(java.util.stream.Collectors.groupingBy(Task::getBaseTaskId));
        return all.stream().filter(t -> t.getBaseTaskId() == null)
                .map(t -> summary(t, t.getParentTaskId() == null ? null : codes.get(t.getParentTaskId()), reports, settingsOf(t),
                        variants.getOrDefault(t.getId(), List.of()), exposure.getOrDefault(t.getId(), TaskExposureService.Exposure.NONE)))
                .toList();
    }

    /** 공개 뒤에는 응시 기록이 용도에 묶이므로 검수 전(HIDDEN) 원본 과제만 바꿀 수 있다 */
    @Transactional
    public TaskSummary changeUsage(String code, Task.Usage usage) {
        Task t = catalog.require(code);
        if (t.getParentTaskId() != null) throw new ConflictException("실전 복사본은 용도를 바꿀 수 없습니다.");
        if (t.getBaseTaskId() != null) throw new ConflictException("언어판은 용도를 따로 바꿀 수 없습니다. 기준 과제에서 바꾸세요.");
        if (t.getStatus() != Task.Status.HIDDEN) {
            throw new ConflictException("공개한 과제는 용도를 바꿀 수 없습니다. 복제해서 새로 만드세요.");
        }
        t.changeUsage(usage, clock.instant());
        records.findByBaseTaskId(t.getId()).forEach(v -> v.changeUsage(usage, clock.instant()));  // 언어판도 같이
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

    /** 기준 과제를 바꾸면 같은 base_task_id 의 언어판도 같이 바뀐다. 언어판만 숨기는 것은 언제나 되고, 공개하는 것은 기준 과제가 공개일 때만 된다 */
    @Transactional
    public TaskSummary changeStatus(String code, Task.Status status) {
        Task t = catalog.require(code);
        if (t.getBaseTaskId() != null && status == Task.Status.OPEN && catalog.require(t.getBaseTaskId()).getStatus() != Task.Status.OPEN) {
            throw new ConflictException("기준 과제가 공개일 때만 다른 언어판을 공개할 수 있어요. 기준 과제를 먼저 공개하세요.");
        }
        apply(t, status);
        if (t.getBaseTaskId() == null) records.findByBaseTaskId(t.getId()).forEach(v -> apply(v, status));
        return summary(t);
    }

    private void apply(Task t, Task.Status status) {
        t.changeStatus(status, clock.instant());
        if (status == Task.Status.OPEN) afterCommit(() -> chunkIndex.indexAsync(t.getCode()));  // 자료 조각 임베딩 미리 채우기(실패해도 공개는 그대로)
    }

    /** 기업 실전(LIVE)용이고 공개(OPEN)여야 한다. 아니면 IllegalArgumentException */
    @Transactional(readOnly = true)
    public List<Task> requireOpenLive(List<String> codes) {
        List<Task> rows = catalog.requireAll(codes);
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
        List<Task> others = t.getBaseTaskId() == null ? records.findByBaseTaskId(t.getId()) : List.of();
        return summary(t, parent, reports, settingsOf(t), others, TaskExposureService.Exposure.NONE);
    }

    /** settings 에서 목록에 필요한 값만: competencies, 고칠 문서(editableFile) 유무 */
    private record SettingsView(List<String> competencies, boolean hasEditableFile) {}

    private SettingsView settingsOf(Task t) {
        if (t.getSettings() == null) return new SettingsView(List.of(), false);
        try {
            JsonNode root = json.readTree(t.getSettings());
            List<String> out = new java.util.ArrayList<>();
            JsonNode arr = root.get("competencies");
            if (arr != null && arr.isArray()) for (JsonNode n : arr) if (n.isTextual()) out.add(n.asText());
            return new SettingsView(out, !root.path("editableFile").asText("").isBlank());
        } catch (Exception e) {
            return new SettingsView(List.of(), false);
        }
    }

    private TaskSummary summary(Task t, String parentCode, Map<Long, Boolean> reports, SettingsView settings, List<Task> others,
            TaskExposureService.Exposure exposure) {
        boolean dev = t.getBaseTaskId() == null && "DEV".equalsIgnoreCase(t.getTrack());
        List<String> languages = dev ? catalog.languages(t, others) : List.of();
        Task.Format format = "DEV".equalsIgnoreCase(t.getTrack()) ? Task.Format.CODE
                : settings.hasEditableFile() ? Task.Format.DOC : Task.Format.QUIZ;
        return new TaskSummary(t.getCode(), t.getTrack().toLowerCase(), t.getTitle(), t.getTimeLimitMin(), t.getUsage(), parentCode,
                t.getStatus(), t.getPublishedAt(), t.getUpdatedAt(), t.getTrack(), t.getDifficulty(), t.getCategory(), t.getSummary(),
                t.getCreatedAt(), reports.containsKey(t.getId()), reports.get(t.getId()), settings.competencies(),
                languages, others.stream().map(Task::getCode).toList(), format, exposure.otherCompanyUses(), exposure.usedByMyCompany(),
                exposure.level(), exposure.companies());
    }
}
