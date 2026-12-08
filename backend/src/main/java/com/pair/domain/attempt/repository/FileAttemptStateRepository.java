package com.pair.domain.attempt.repository;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.exception.AttemptNotFoundException;
import com.pair.domain.attempt.exception.FileNotEditableException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 채점 툴 샘플 응시(grader/samples)에만 쓴다.
 * {root}/{id}/ 아래에 attempt.json, turns.jsonl, events.jsonl, workspace/, snapshots/, report.json
 */
public class FileAttemptStateRepository implements AttemptStateRepository {

    private final Path root;
    private final ObjectMapper json;
    private final ObjectMapper pretty;

    public FileAttemptStateRepository(Path root, ObjectMapper json) {
        this.root = root.toAbsolutePath();
        this.json = json;
        this.pretty = json.copy().enable(SerializationFeature.INDENT_OUTPUT);
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public List<String> ids() {
        try (Stream<Path> s = Files.list(root)) {
            return s.filter(Files::isDirectory).map(p -> p.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public String location(String id) {
        return dir(id).toString();
    }

    public Path dir(String id) {
        if (!id.matches("[a-z0-9-]+")) throw new IllegalArgumentException("잘못된 응시 ID: " + id);
        return root.resolve(id);
    }

    public Path workspace(String id) {
        return dir(id).resolve("workspace");
    }

    @Override
    public synchronized void create(AttemptStateDto a, Map<String, String> files) {
        try {
            Path ws = workspace(a.id());
            Files.createDirectories(ws);
            for (var e : files.entrySet()) writeFile(ws, e.getKey(), e.getValue());
            save(a);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public synchronized void save(AttemptStateDto a) {
        writeJson(dir(a.id()).resolve("attempt.json"), a);
    }

    @Override
    public AttemptStateDto load(String id) {
        Path p = dir(id).resolve("attempt.json");
        if (!Files.exists(p)) throw new AttemptNotFoundException("없는 응시입니다: " + id);
        try {
            return json.readValue(p.toFile(), AttemptStateDto.class);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("응시 기록을 읽지 못했습니다: " + id, e);
        }
    }

    @Override
    public Map<String, String> readFiles(String id) {
        Path ws = workspace(id);
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> s = Files.walk(ws)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                out.put(ws.relativize(p).toString().replace('\\', '/'), Files.readString(p, StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    @Override
    public synchronized void writeWorkspaceFile(String id, String rel, String content) {
        try {
            Path ws = workspace(id);
            Path target = ws.resolve(rel).normalize();
            if (!target.startsWith(ws) || !Files.exists(target)) {
                throw new FileNotEditableException("수정할 수 없는 파일입니다: " + rel);
            }
            Files.writeString(target, content, StandardCharsets.UTF_8);
            Path snap = dir(id).resolve("snapshots").resolve(Instant.now().toEpochMilli() + "_" + rel.replace("/", "__"));
            Files.createDirectories(snap.getParent());
            Files.writeString(snap, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** AI 수정 제안으로 새 파일을 만들 때. 작업 폴더 안의 소스, .md 파일만 허용하고 logs/, 자료/ 아래는 막는다. */
    @Override
    public synchronized void createWorkspaceFile(String id, String rel) {
        try {
            Path ws = workspace(id);
            Path target = ws.resolve(rel).normalize();
            if (!target.startsWith(ws) || AttemptStateRepository.notCreatable(rel)) throw new FileNotEditableException("이 경로에는 파일을 만들 수 없습니다: " + rel);
            if (Files.exists(target)) return;
            Files.createDirectories(target.getParent());
            Files.writeString(target, "", StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void writeFile(Path ws, String rel, String content) throws IOException {
        Path target = ws.resolve(rel).normalize();
        if (!target.startsWith(ws)) throw new IllegalArgumentException(rel);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content, StandardCharsets.UTF_8);
    }

    @Override
    public synchronized void appendTurn(String id, ChatTurnStateDto turn) {
        appendLine(dir(id).resolve("turns.jsonl"), toJson(turn));
    }

    @Override
    public List<ChatTurnStateDto> turns(String id) {
        return readLines(dir(id).resolve("turns.jsonl"), ChatTurnStateDto.class);
    }

    @Override
    public synchronized void appendEvent(String id, String type, Map<String, Object> data) {
        Map<String, Object> e = new TreeMap<>(data);
        e.put("type", type);
        e.put("at", Instant.now().toString());
        appendLine(dir(id).resolve("events.jsonl"), toJson(e));
    }

    @Override
    public List<JsonNode> events(String id) {
        return readLines(dir(id).resolve("events.jsonl"), JsonNode.class);
    }

    /**
     * 비개발 샘플의 문항 답: {root}/eval-biz-answers.json 의 answers.{응시 ID} 에서 "Q1", "Q2" ... 키의 글을 읽는다
     * (객관식은 "4. 다온 지역", 단답형은 글 그대로, 안 푼 문항은 null). 그 파일이나 응시가 없으면 빈 맵.
     */
    @Override
    public Map<Integer, String> questionAnswers(String id) {
        Map<Integer, String> out = new TreeMap<>();
        Path p = root.resolve("eval-biz-answers.json");
        if (!Files.exists(p)) return out;
        try {
            JsonNode mine = json.readTree(p.toFile()).path("answers").path(id);
            mine.properties().forEach(e -> {
                String k = e.getKey();
                if (k.matches("Q\\d+") && e.getValue().isTextual()) out.put(Integer.parseInt(k.substring(1)), e.getValue().asText());
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    @Override
    public void writeReport(String id, Object report) {
        writeJson(dir(id).resolve("report.json"), report);
    }

    @Override
    public JsonNode readReport(String id) {
        Path p = dir(id).resolve("report.json");
        if (!Files.exists(p)) return null;
        try {
            return json.readTree(p.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void writeJson(Path p, Object v) {
        try {
            Files.createDirectories(p.getParent());
            Files.writeString(p, pretty.writeValueAsString(v), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String toJson(Object v) {
        try {
            return json.writeValueAsString(v);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void appendLine(Path p, String line) {
        try {
            Files.createDirectories(p.getParent());
            Files.writeString(p, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private <T> List<T> readLines(Path p, Class<T> type) {
        List<T> out = new ArrayList<>();
        if (!Files.exists(p)) return out;
        try {
            for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) out.add(json.readValue(line, type));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }
}
