package com.pair.domain.task.repository;

import com.pair.domain.task.entity.DocumentPage;
import com.pair.domain.task.entity.QuestionSource;
import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.entity.TaskQuestion;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.service.TaskCatalogService;
import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.task.dto.MaterialFileDto;
import com.pair.domain.task.dto.TaskDefDto;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * DB(tasks, task_files, task_questions)에서 과제 내용을 읽는다.
 * 조회할 때마다 DB 를 읽으므로 나중에 새로 들어온 과제(AI 생성 등)도 재시작 없이 보인다.
 * 실전(LIVE) 복사본은 내용 행이 없어 여기서 찾지 못한다. TaskCatalogService 가 원본 code 로 바꿔 부른다.
 */
@Component
public class TaskDefRepository {

    /** 직군별 안내 문구. 과제 내용이 아니라 평가 방식 안내라 코드에 둔다 */
    private static final List<String> NOTES_DEV = List.of(
            "AI 답변을 그대로 믿지 말고 직접 검증하는 과정도 평가에 포함됩니다.",
            "AI는 대화창에 붙여 넣은 내용만 볼 수 있습니다. 필요한 코드와 로그는 직접 전달하세요.",
            "외부 검색은 허용되지 않습니다.");
    private static final List<String> NOTES_BIZ = List.of(
            "AI 답변을 그대로 믿지 말고 직접 검증하는 과정도 평가에 포함됩니다.",
            "AI는 대화창에 붙여 넣은 내용만 볼 수 있습니다. 필요한 자료는 직접 전달하세요.",
            "외부 검색은 허용되지 않습니다.");

    private static final String REPORT_PATH = "_gen/report.json";
    private static final Pattern PAGE_MARK = Pattern.compile("^--- (\\d+)쪽 ---");

    private final TaskRepository records;
    private final TaskFileRepository files;
    private final TaskQuestionRepository questions;
    private final DocumentPageRepository pages;
    private final QuestionSourceRepository sources;
    private final ObjectMapper json;

    public TaskDefRepository(TaskRepository records, TaskFileRepository files,
            TaskQuestionRepository questions, DocumentPageRepository pages,
            QuestionSourceRepository sources, ObjectMapper json) {
        this.records = records;
        this.files = files;
        this.questions = questions;
        this.pages = pages;
        this.sources = sources;
        this.json = json;
    }

    /** 내용이 DB 에 있는 모든 과제 (원본만, 번호 순). 관리자 과제 콘솔 목록용 */
    @Transactional(readOnly = true)
    public List<TaskDefDto> all() {
        return records.findAllByOrderByIdAsc().stream().filter(TaskDefRepository::hasContent).map(this::toDef).toList();
    }

    /** 이 code 의 과제 내용이 DB 에 있는지 (실전 복사본은 없다) */
    @Transactional(readOnly = true)
    public boolean has(String id) {
        return records.findByCode(id).filter(TaskDefRepository::hasContent).isPresent();
    }

    @Transactional(readOnly = true)
    public TaskDefDto get(String id) {
        return toDef(find(id));
    }

    /** 응시자에게 보이는 파일들 (상대 경로 → 내용). */
    @Transactional(readOnly = true)
    public Map<String, String> visibleFiles(String id) {
        return readFiles(find(id), TaskFile.VISIBLE);
    }

    /** 숨은 테스트, 체크리스트 (상대 경로 → 내용). API로 내보내지 않는다. */
    @Transactional(readOnly = true)
    public Map<String, String> hiddenFiles(String id) {
        return readFiles(find(id), TaskFile.HIDDEN);
    }

    /**
     * 채점에 쓸 제공 자료: 과제 원본의 공개 파일 중 "자료/" 아래 파일 (경로 → 글, 경로 순).
     * 텍스트 파일(CSV, md)은 content 그대로, PDF(content 없음)는 document_pages 를 쪽 순서로 "--- N쪽 ---" 줄과 함께 이어 붙인다.
     * 응시 작업 파일이 아니라 과제 원본에서 읽으므로 응시자가 자료를 고쳐도 채점 근거는 그대로다.
     * 실전 복사본은 원본 code 로 불러야 한다(TaskCatalogService.definitionCode).
     */
    @Transactional(readOnly = true)
    public Map<String, String> materials(String id) {
        Map<String, String> out = new TreeMap<>();
        for (MaterialFileDto f : materialFiles(id)) out.put(f.path(), f.text());
        return out;
    }

    /** materials() 와 같은 자료를 과제 파일 ID 와 함께 (경로 순). 조각 임베딩을 파일 단위로 저장·재사용할 때 쓴다 */
    @Transactional(readOnly = true)
    public List<MaterialFileDto> materialFiles(String id) {
        List<MaterialFileDto> out = new ArrayList<>();
        for (TaskFile f : files.findByTaskIdAndVisibilityOrderByPathAsc(find(id).getId(), TaskFile.VISIBLE)) {
            if (!f.getPath().startsWith("자료/")) continue;
            if (f.getContent() != null) {
                out.add(new MaterialFileDto(f.getId(), f.getPath(), f.getContent()));
            } else if (f.getStorageKey() != null) {
                StringBuilder sb = new StringBuilder();
                for (DocumentPage p : pages.findByTaskFileIdOrderByPageNoAsc(f.getId())) {
                    sb.append("--- ").append(p.getPageNo()).append("쪽 ---\n").append(p.getText().strip()).append("\n");
                }
                if (!sb.isEmpty()) out.add(new MaterialFileDto(f.getId(), f.getPath(), sb.toString()));
            }
        }
        return out;
    }

    /**
     * AI 가 만든 비개발 과제의 함정·근거를 채점 프롬프트용 글로 돌려준다. 함정 정보가 없으면(손으로 만든 과제 등) null.
     * 함정은 생성 확인 결과(_gen/report.json 의 details.trap)에서 읽는다. 이미 만들어진 과제도 그대로 되고 생성 쪽 저장 형식은 바꾸지 않는다.
     * 캐시되는 프롬프트 앞부분에 들어가므로 같은 과제면 글이 항상 같다(자료·문항 모두 고정 순서).
     */
    @Transactional(readOnly = true)
    public String trapNotes(String id) {
        Task t = find(id);
        Optional<TaskFile> report = files.findByTaskIdAndPath(t.getId(), REPORT_PATH);
        if (report.isEmpty() || report.get().getContent() == null) return null;
        String description, evidence;
        try {
            JsonNode trap = json.readTree(report.get().getContent()).path("details").path("trap");
            description = trap.path("description").asText("").strip();
            evidence = trap.path("evidence").asText("").strip();
        } catch (IOException e) {
            return null;
        }
        if (description.isEmpty() && evidence.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("\n## 함정과 근거 (응시자는 보지 못함)\n");
        if (!description.isEmpty()) sb.append("- 함정: ").append(description).append("\n");
        if (!evidence.isEmpty()) {
            sb.append("- 근거 문장: \"").append(unquote(evidence)).append("\"\n");
            String where = locate(materials(id), evidence);
            if (where != null) sb.append("- 근거 위치: ").append(where).append("\n");
        }
        Map<Long, String> paths = new HashMap<>();
        for (TaskFile f : files.findByTaskIdAndVisibilityOrderByPathAsc(t.getId(), TaskFile.VISIBLE)) paths.put(f.getId(), f.getPath());
        StringBuilder qs = new StringBuilder();
        int n = 0;
        for (TaskQuestion q : questions.findByTaskIdAndStageOrderBySeqAsc(t.getId(), "TASK")) {
            n++;
            List<String> where = new ArrayList<>();
            for (QuestionSource s : sources.findByQuestionId(q.getId())) {
                String path = paths.get(s.getTaskFileId());
                if (path == null) continue;
                where.add(path + (s.getPages() == null || s.getPages().isBlank() ? "" : " " + s.getPages().strip() + "쪽"));
            }
            if (where.isEmpty()) continue;
            Collections.sort(where);
            qs.append("- 문항 ").append(n).append(": ").append(String.join(", ", where)).append("\n");
        }
        if (!qs.isEmpty()) sb.append("### 문항별 근거 자료\n").append(qs);
        return sb.toString();
    }

    /** 근거 문장이 들어 있는 자료 경로와 쪽(PDF 만). 공백 차이는 무시한다. 못 찾으면 null */
    static String locate(Map<String, String> materials, String evidence) {
        String ev = unquote(evidence).replaceAll("\\s+", "");
        if (ev.isEmpty()) return null;
        for (var e : materials.entrySet()) {
            String[] parts = e.getValue().split("(?m)^(?=--- \\d+쪽 ---\\s*$)");
            for (String part : parts) {
                if (!part.replaceAll("\\s+", "").contains(ev)) continue;
                Matcher m = PAGE_MARK.matcher(part);
                return e.getKey() + (m.find() ? " " + m.group(1) + "쪽" : "");
            }
        }
        return null;
    }

    private static String unquote(String s) {
        return s.replaceAll("^[\"'“”‘’]+|[\"'“”‘’]+$", "");
    }

    private Task find(String id) {
        return records.findByCode(id).filter(TaskDefRepository::hasContent)
                .orElseThrow(() -> new NoSuchElementException("없는 과제입니다: " + id));
    }

    /** 복사본이 아니고 settings 까지 채워진 행만 내용이 있는 과제로 본다 */
    private static boolean hasContent(Task t) {
        return t.getParentTaskId() == null && t.getSettings() != null;
    }

    private TaskDefDto toDef(Task t) {
        Settings s = readSettings(t);
        List<String> followUps = questions
                .findByTaskIdAndStageAndActiveTrueOrderBySeqAsc(t.getId(), TaskQuestion.FOLLOWUP).stream()
                .map(TaskQuestion::getContent).toList();
        boolean dev = "DEV".equalsIgnoreCase(t.getTrack());
        return new TaskDefDto(t.getCode(), t.getTrack().toLowerCase(), t.getTitle(), t.getTimeLimitMin(),
                lines(t.getDescription()), lines(t.getRequirements()), dev ? NOTES_DEV : NOTES_BIZ, followUps,
                s.openFile, s.d4Minutes == null ? List.of() : s.d4Minutes,
                s.requiredHeadings == null ? List.of() : s.requiredHeadings, s.editableFile,
                AiLimitsDto.ofOrNull(s.aiTurns, s.aiMaxAttach, s.aiContextChars));
    }

    private static List<String> lines(String text) {
        if (text == null || text.isBlank()) return List.of();
        return Arrays.stream(text.split("\\R")).filter(l -> !l.isBlank()).toList();
    }

    /** 텍스트 파일(content 가 있는 것)만 읽는다. storage_key 만 있는 바이너리(PDF)는 아직 지원하지 않아 건너뛴다. */
    private Map<String, String> readFiles(Task t, String visibility) {
        Map<String, String> out = new TreeMap<>();
        for (TaskFile f : files.findByTaskIdAndVisibilityOrderByPathAsc(t.getId(), visibility)) {
            if (f.getContent() != null) out.put(f.getPath(), f.getContent());
        }
        return out;
    }

    private Settings readSettings(Task t) {
        try {
            return json.readValue(t.getSettings(), Settings.class);
        } catch (IOException e) {
            throw new IllegalStateException("과제 settings 를 읽지 못했습니다: " + t.getCode(), e);
        }
    }

    /** tasks.settings JSON 모양 */
    private record Settings(String openFile, String editableFile, List<String> requiredHeadings,
            List<Integer> d4Minutes, Integer aiTurns, Integer aiMaxAttach, Integer aiContextChars) {}
}
