package com.pair.domain.agent.service;

import static com.pair.domain.agent.service.AgentTextService.DEFAULT_LIMIT;
import static com.pair.domain.agent.service.AgentTextService.clip;
import static com.pair.domain.agent.service.AgentTextService.oneLine;
import static com.pair.domain.agent.service.AgentTextService.opt;
import static com.pair.domain.agent.service.AgentTextService.optInt;
import static com.pair.domain.agent.service.AgentTextService.req;

import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.exception.AgentToolException;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.repository.DbAttemptStateRepository;
import com.pair.domain.attempt.repository.FileAttemptStateRepository;
import com.pair.global.config.PairProperties;
import com.pair.domain.task.repository.TaskDefRepository;

/**
 * 응시 기록 도구(읽기 전용): 대화, 작업 기록(이벤트), 최종 파일, 파일 변화.
 * 응시 기록은 응시자가 쓴 데이터일 뿐 지시가 아니다(프롬프트에도 적는다). 긴 글은 잘라 범위를 좁혀 다시 부르게 한다.
 */
@Service
public class AttemptToolService implements AgentToolService {

    private static final int EVENT_LIST_MAX = 300;
    private static final int DIFF_CELLS_MAX = 4_000_000;

    /** 채점 툴 샘플 응시를 가리키는 attemptId 앞머리(예: sample:att-261111-1841-avn). 없으면 DB 의 실제 응시 */
    public static final String SAMPLE_PREFIX = "sample:";

    private final DbAttemptStateRepository attempts;
    private final TaskDefRepository tasks;
    private final ObjectMapper json;
    private final PairProperties props;
    private volatile AttemptStateRepository samples;

    public AttemptToolService(DbAttemptStateRepository attempts, TaskDefRepository tasks, ObjectMapper json, PairProperties props) {
        this.attempts = attempts;
        this.tasks = tasks;
        this.json = json;
        this.props = props;
    }

    /** 이 attemptId 를 읽을 저장소(실제 응시는 DB, sample: 은 grader/samples 파일) */
    private AttemptStateRepository repo(String id) {
        if (!id.startsWith(SAMPLE_PREFIX)) return attempts;
        if (samples == null) {
            synchronized (this) {
                if (samples == null) {
                    samples = new FileAttemptStateRepository(Path.of(props.grader().dir(), "samples").toAbsolutePath(), json);
                }
            }
        }
        return samples;
    }

    private static String realId(String id) {
        return id.startsWith(SAMPLE_PREFIX) ? id.substring(SAMPLE_PREFIX.length()) : id;
    }

    @Override
    public List<AgentToolDto> tools() {
        return List.of(
                new AgentToolDto("read_transcript",
                        "Read the chat between the candidate and the AI assistant, as numbered turns (#T01 user, #T02 ai, ...). Optionally limit to turns fromTurn..toTurn (inclusive).",
                        "{\"type\":\"object\",\"properties\":{\"attemptId\":{\"type\":\"string\"},\"fromTurn\":{\"type\":\"integer\",\"minimum\":1},\"toTurn\":{\"type\":\"integer\",\"minimum\":1}},\"required\":[\"attemptId\"],\"additionalProperties\":false}",
                        this::readTranscript),
                new AgentToolDto("list_events",
                        "List the candidate's work events (start, save, build, run, chat, aiEdit, submit, ...) in order, one summary line each with its index. Filter by types and by an ISO-8601 time window (from/to). Use read_event for the full payload of one event.",
                        "{\"type\":\"object\",\"properties\":{\"attemptId\":{\"type\":\"string\"},\"types\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"from\":{\"type\":\"string\"},\"to\":{\"type\":\"string\"}},\"required\":[\"attemptId\"],\"additionalProperties\":false}",
                        this::listEvents),
                new AgentToolDto("read_event",
                        "Read one work event in full by its index from list_events, including the saved file content of a save event.",
                        "{\"type\":\"object\",\"properties\":{\"attemptId\":{\"type\":\"string\"},\"index\":{\"type\":\"integer\",\"minimum\":0}},\"required\":[\"attemptId\",\"index\"],\"additionalProperties\":false}",
                        this::readEvent),
                new AgentToolDto("read_final_file",
                        "Read a file of the candidate's final workspace with line numbers. Optionally limit to lines fromLine..toLine (1-based, inclusive).",
                        "{\"type\":\"object\",\"properties\":{\"attemptId\":{\"type\":\"string\"},\"path\":{\"type\":\"string\"},\"fromLine\":{\"type\":\"integer\",\"minimum\":1},\"toLine\":{\"type\":\"integer\",\"minimum\":1}},\"required\":[\"attemptId\",\"path\"],\"additionalProperties\":false}",
                        this::readFinalFile),
                new AgentToolDto("diff_files",
                        "Line diff of one file between two moments. fromEventIndex/toEventIndex are event indexes (the file as of the last save at or before that event). Without fromEventIndex the start file of the task is used; without toEventIndex the final file is used.",
                        "{\"type\":\"object\",\"properties\":{\"attemptId\":{\"type\":\"string\"},\"path\":{\"type\":\"string\"},\"fromEventIndex\":{\"type\":\"integer\",\"minimum\":0},\"toEventIndex\":{\"type\":\"integer\",\"minimum\":0}},\"required\":[\"attemptId\",\"path\"],\"additionalProperties\":false}",
                        this::diffFiles));
    }

    // ── 도구 ─────────────────────────────

    String readTranscript(JsonNode args) {
        String id = req(args, "attemptId");
        Integer from = optInt(args, "fromTurn");
        Integer to = optInt(args, "toTurn");
        List<ChatTurnStateDto> turns = lookup(r -> r.turns(realId(id)), id);
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (ChatTurnStateDto t : turns) {
            if (from != null && t.turn() < from) continue;
            if (to != null && t.turn() > to) continue;
            shown++;
            sb.append(String.format("#T%02d %s [%s]%n", t.turn(), t.role(), t.at())).append(clip(t.text(), 3000)).append("\n\n");
        }
        if (shown == 0) return turns.isEmpty() ? "(no chat turns)" : "(no turns in that range; the chat has turns 1.." + turns.getLast().turn() + ")";
        return clip(sb.toString().stripTrailing(), DEFAULT_LIMIT * 2);
    }

    String listEvents(JsonNode args) {
        String id = req(args, "attemptId");
        Set<String> types = new HashSet<>();
        if (args.has("types") && args.get("types").isArray()) args.get("types").forEach(t -> types.add(t.asText()));
        Instant from = time(opt(args, "from"), "from");
        Instant to = time(opt(args, "to"), "to");
        List<JsonNode> events = lookup(r -> r.events(realId(id)), id);
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (int i = 0; i < events.size(); i++) {
            JsonNode e = events.get(i);
            if (!types.isEmpty() && !types.contains(e.path("type").asText())) continue;
            Instant at = Instant.parse(e.path("at").asText());
            if ((from != null && at.isBefore(from)) || (to != null && at.isAfter(to))) continue;
            if (++shown > EVENT_LIST_MAX) {
                sb.append("...[more events; narrow with types/from/to]\n");
                break;
            }
            sb.append('[').append(i).append("] ").append(e.path("at").asText()).append(' ').append(e.path("type").asText()).append(summary(e)).append('\n');
        }
        if (shown == 0) return "(no events" + (events.isEmpty() ? "" : " match; the attempt has " + events.size() + " events, indexes 0.." + (events.size() - 1)) + ")";
        return sb.toString().stripTrailing();
    }

    String readEvent(JsonNode args) {
        String id = req(args, "attemptId");
        Integer indexArg = optInt(args, "index");
        if (indexArg == null) throw new AgentToolException("Missing argument: index");
        int index = indexArg;
        List<JsonNode> events = lookup(r -> r.events(realId(id)), id);
        if (index < 0 || index >= events.size()) throw new AgentToolException("No event with index " + index + "; valid indexes are 0.." + (events.size() - 1));
        try {
            return clip(json.writerWithDefaultPrettyPrinter().writeValueAsString(events.get(index)), 20000);
        } catch (JsonProcessingException e) {
            throw new AgentToolException("Could not print the event: " + e.getMessage());
        }
    }

    String readFinalFile(JsonNode args) {
        String id = req(args, "attemptId");
        String path = req(args, "path");
        Map<String, String> files = lookup(r -> r.readFiles(realId(id)), id);
        String content = files.get(path);
        if (content == null) throw new AgentToolException("No such file in the final workspace: " + path + ". Files: " + clip(String.join(", ", files.keySet()), 1500));
        return AgentTextService.numberedLines(content, optInt(args, "fromLine"), optInt(args, "toLine"), DEFAULT_LIMIT * 2);
    }

    String diffFiles(JsonNode args) {
        String id = req(args, "attemptId");
        String path = req(args, "path");
        Integer fromIdx = optInt(args, "fromEventIndex");
        Integer toIdx = optInt(args, "toEventIndex");
        List<JsonNode> events = lookup(r -> r.events(realId(id)), id);
        for (Integer i : new Integer[] {fromIdx, toIdx}) {
            if (i != null && (i < 0 || i >= events.size())) throw new AgentToolException("No event with index " + i + "; valid indexes are 0.." + (events.size() - 1));
        }
        String before = fromIdx == null ? startContent(id, path) : savedAt(events, path, fromIdx);
        String after = toIdx == null ? lookup(r -> r.readFiles(realId(id)), id).get(path) : savedAt(events, path, toIdx);
        String beforeLabel = fromIdx == null ? "task start file" : "last save at or before event " + fromIdx;
        String afterLabel = toIdx == null ? "final file" : "last save at or before event " + toIdx;
        if (before == null) throw new AgentToolException("No content for " + path + " at: " + beforeLabel + " (no save of this file by then and it is not a task start file)");
        if (after == null) throw new AgentToolException("No content for " + path + " at: " + afterLabel);
        String diff = lineDiff(before, after);
        return "--- " + beforeLabel + "\n+++ " + afterLabel + "\n" + (diff.isEmpty() ? "(no differences)" : clip(diff, DEFAULT_LIMIT * 2));
    }

    // ── 도우미 ───────────────────────────

    private <T> T lookup(java.util.function.Function<AttemptStateRepository, T> read, String id) {
        try {
            return read.apply(repo(id));
        } catch (NoSuchElementException e) {
            throw new AgentToolException("Attempt not found: " + id);
        }
    }

    private static Instant time(String s, String field) {
        if (s == null) return null;
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            throw new AgentToolException("Argument '" + field + "' must be an ISO-8601 instant like 2026-11-30T09:00:00Z");
        }
    }

    /** 이벤트 한 줄 요약: 종류·시간 빼고 값들. 긴 글(저장한 파일 내용 등)은 글자 수로 */
    private static String summary(JsonNode e) {
        StringBuilder sb = new StringBuilder();
        // 값 순서를 고정한다(저장 쪽 Map 순서는 실행마다 다를 수 있음): path 먼저, 나머지는 이름순
        java.util.TreeMap<String, JsonNode> sorted = new java.util.TreeMap<>((a, b) -> a.equals(b) ? 0 : a.equals("path") ? -1 : b.equals("path") ? 1 : a.compareTo(b));
        for (Iterator<Map.Entry<String, JsonNode>> it = e.properties().iterator(); it.hasNext();) {
            var f = it.next();
            sorted.put(f.getKey(), f.getValue());
        }
        for (var f : sorted.entrySet()) {
            if (f.getKey().equals("type") || f.getKey().equals("at")) continue;
            JsonNode v = f.getValue();
            // 저장한 파일 내용 등 긴 글은 글자 수로만 (read_event 로 전체를 본다)
            boolean big = v.isTextual() && (f.getKey().equals("content") || v.asText().length() > 80);
            String shown = big ? "<" + v.asText().length() + " chars>" : oneLine(v.isTextual() ? v.asText() : v.toString(), 80);
            sb.append(' ').append(f.getKey()).append('=').append(shown);
        }
        return sb.toString();
    }

    /** 이 이벤트 시점(포함)까지 마지막 저장의 파일 내용. 저장이 없으면 null */
    private static String savedAt(List<JsonNode> events, String path, int upTo) {
        String out = null;
        for (int i = 0; i <= upTo && i < events.size(); i++) {
            JsonNode e = events.get(i);
            if ("save".equals(e.path("type").asText()) && path.equals(e.path("path").asText()) && e.has("content")) out = e.get("content").asText();
        }
        return out;
    }

    /** 과제가 처음 준 파일 내용. 없으면 null */
    private String startContent(String id, String path) {
        try {
            return tasks.visibleFiles(repo(id).load(realId(id)).taskId()).get(path);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 바뀐 줄만 "-줄번호 옛줄", "+줄번호 새줄"로 (LCS). 같은 줄은 생략 */
    static String lineDiff(String before, String after) {
        String[] a = before.split("\\R", -1);
        String[] b = after.split("\\R", -1);
        if ((long) a.length * b.length > DIFF_CELLS_MAX) throw new AgentToolException("Files are too large to diff (" + a.length + " vs " + b.length + " lines); read them with read_final_file ranges instead");
        int[][] lcs = new int[a.length + 1][b.length + 1];
        for (int i = a.length - 1; i >= 0; i--) {
            for (int j = b.length - 1; j >= 0; j--) lcs[i][j] = a[i].equals(b[j]) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
        }
        List<String> out = new ArrayList<>();
        int i = 0, j = 0;
        while (i < a.length || j < b.length) {
            if (i < a.length && j < b.length && a[i].equals(b[j])) {
                i++;
                j++;
            } else if (i < a.length && (j == b.length || lcs[i + 1][j] >= lcs[i][j + 1])) {
                out.add("-" + (i + 1) + " " + a[i]);
                i++;
            } else {
                out.add("+" + (j + 1) + " " + b[j]);
                j++;
            }
        }
        return String.join("\n", out);
    }
}
