package com.pair.domain.task;

import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.entity.TaskQuestion;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.dto.TaskDefDto;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.ObjectMapper;

/** H2 는 Flyway 를 안 돌리므로 V3(과제 행)·V6(과제 내용)과 같은 행을 넣는다. src/test/resources/task-fixtures/{code}/ (task.json, files/, hidden/)가 옛 폴더 그대로의 내용 원본이다. 테스트끼리 DB 를 같이 쓰므로 매번 공개(OPEN) 상태로 되돌리고 내용 행도 다시 넣는다. */
public final class TestTasks {

    public static final String SELF_DEV = "order-deadlock";
    public static final String SELF_BIZ = "pricing-plan";
    public static final String LIVE_DEV = "order-deadlock-live";
    public static final String LIVE_BIZ = "pricing-plan-live";

    private static final ObjectMapper JSON = new ObjectMapper();

    private TestTasks() {}

    public static void seed(TaskRepository repo) {
        Instant at = Instant.parse("2026-11-19T00:00:00Z");
        Task devSelf = new Task(1L, SELF_DEV, "주문 처리 장애 원인 분석", "DEV", 60, Task.Usage.SELF, Task.Status.OPEN, null, 1L, at);
        Task bizSelf = new Task(2L, SELF_BIZ, "신규 저가 요금제 출시 기획안", "BIZ", 60, Task.Usage.SELF, Task.Status.OPEN, null, 1L, at);
        fillContent(devSelf, SELF_DEV);
        fillContent(bizSelf, SELF_BIZ);
        repo.save(devSelf);
        repo.save(bizSelf);
        repo.save(new Task(3L, LIVE_DEV, "주문 처리 장애 원인 분석", "DEV", 60, Task.Usage.LIVE, Task.Status.OPEN, 1L, 1L, at));
        repo.save(new Task(4L, LIVE_BIZ, "신규 저가 요금제 출시 기획안", "BIZ", 60, Task.Usage.LIVE, Task.Status.OPEN, 2L, 1L, at));
    }

    public static void seed(TaskRepository repo, TaskFileRepository files, TaskQuestionRepository questions) {
        seed(repo);
        seedContent(files, questions, 1L, SELF_DEV);
        seedContent(files, questions, 2L, SELF_BIZ);
    }

    public static void seedContent(TaskFileRepository files, TaskQuestionRepository questions, long taskId, String code) {
        files.deleteAll(files.findAll().stream().filter(f -> f.getTaskId() == taskId).toList());
        questions.deleteAll(questions.findAll().stream().filter(q -> q.getTaskId() == taskId).toList());
        for (var e : fixtureFiles(code, "files").entrySet()) {
            files.save(new TaskFile(taskId, e.getKey(), e.getValue(), "text/plain", e.getValue().getBytes(StandardCharsets.UTF_8).length, TaskFile.VISIBLE, false));
        }
        for (var e : fixtureFiles(code, "hidden").entrySet()) {
            files.save(new TaskFile(taskId, e.getKey(), e.getValue(), "text/plain", e.getValue().getBytes(StandardCharsets.UTF_8).length, TaskFile.HIDDEN, true));
        }
        List<String> followUps = fixture(code).followUps();
        for (int i = 0; i < followUps.size(); i++) {
            questions.save(new TaskQuestion(taskId, TaskQuestion.FOLLOWUP, "ESSAY", i + 1, followUps.get(i)));
        }
    }

    public static TaskDefDto fixture(String code) {
        try {
            return JSON.readValue(dir(code).resolve("task.json").toFile(), TaskDefDto.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 줄바꿈은 LF 로 맞춘다(checkout 설정에 따라 CRLF 일 수 있음) */
    public static Map<String, String> fixtureFiles(String code, String folder) {
        Path base = dir(code).resolve(folder);
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(base)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) {
                String rel = base.relativize(p).toString().replace('\\', '/');
                out.put(rel, Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n"));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    private static void fillContent(Task t, String code) {
        TaskDefDto d = fixture(code);
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("openFile", d.openFile());
        settings.put("editableFile", d.editableFile());
        settings.put("requiredHeadings", d.requiredHeadings());
        settings.put("d4Minutes", d.d4Minutes());
        if (d.deliverable() != null) settings.put("deliverable", d.deliverable());
        try {
            t.setContent(String.join("\n", d.description()), String.join("\n", d.requirements()), JSON.writeValueAsString(settings));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path dir(String code) {
        try {
            return Path.of(Objects.requireNonNull(TestTasks.class.getResource("/task-fixtures/" + code)).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
