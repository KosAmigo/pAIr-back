package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.dto.DevDraftDto.AltSolution;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.DevDraftDto.WrongFix;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.pair.domain.task.exception.TaskNotFoundException;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 저장된 Java 개발 과제를 생성 때의 DevDraftDto 로 되돌린다(GeneratedTaskRepository 저장의 역연산).
 * 이미 만든 과제에 Python·C++ 언어판을 나중에 붙일 때 번역의 입력으로 쓴다.
 */
@Service
@RequiredArgsConstructor
public class DevDraftRestoreService {

    private static final String SOLUTION_DIR = GeneratedTaskRepository.SOLUTION_DIR;
    private static final String WRONG_DIR = GeneratedTaskRepository.WRONG_FIX_DIR;
    private static final String ALT_DIR = GeneratedTaskRepository.ALT_SOLUTION_DIR;

    /** 복원 결과: 기준 과제, 생성 때 폼, 복원한 draft */
    public record Restored(Task task, TaskGenRequest form, DevDraftDto draft) {}

    private final TaskRepository tasks;
    private final TaskFileRepository files;
    private final ObjectMapper json;

    @Transactional(readOnly = true)
    public Restored restore(String code) {
        Task t = tasks.findByCode(code).orElseThrow(() -> new TaskNotFoundException(code));
        return restore(t);
    }

    @Transactional(readOnly = true)
    public Restored restore(Task t) {
        List<TaskFile> rows = files.findByTaskId(t.getId());
        JsonNode report = readJson(find(rows, GeneratedTaskRepository.REPORT_PATH));
        JsonNode settings = readJson(t.getSettings());
        TaskGenRequest form = form(t, report, settings);
        JsonNode details = report.path("details");

        List<FileDraft> visible = new ArrayList<>();
        List<FileDraft> hidden = new ArrayList<>();
        List<FileDraft> solution = new ArrayList<>();
        String answer = "";
        Map<String, String> wrongReason = new TreeMap<>(NUMERIC);
        Map<String, List<FileDraft>> wrongFiles = new TreeMap<>(NUMERIC);
        Map<String, String> altNote = new TreeMap<>(NUMERIC);
        Map<String, List<FileDraft>> altFiles = new TreeMap<>(NUMERIC);
        for (TaskFile f : rows.stream().sorted(java.util.Comparator.comparing(TaskFile::getId)).toList()) {
            String p = f.getPath();
            String c = f.getContent() == null ? "" : f.getContent();
            if (TaskFile.VISIBLE.equals(f.getVisibility())) {
                visible.add(new FileDraft(p, c));
            } else if (p.equals("answer.md")) {
                answer = c;
            } else if (p.startsWith(SOLUTION_DIR)) {
                solution.add(new FileDraft(stripTxt(p.substring(SOLUTION_DIR.length())), c));
            } else if (p.startsWith(WRONG_DIR)) {
                collect(p.substring(WRONG_DIR.length()), c, "reason.md", wrongReason, wrongFiles);
            } else if (p.startsWith(ALT_DIR)) {
                collect(p.substring(ALT_DIR.length()), c, "note.md", altNote, altFiles);
            } else if (p.startsWith(OutputCaseService.CASES_DIR)) {
                hidden.add(new FileDraft(p, c)); // 출력 비교형 숨은 사례는 경로 그대로 저장한다
            } else if (!p.startsWith("_gen/")) {
                hidden.add(new FileDraft("test/" + p, c));
            }
        }
        List<WrongFix> wrong = wrongReason.entrySet().stream()
                .map(e -> new WrongFix(e.getValue(), wrongFiles.getOrDefault(e.getKey(), List.of()))).toList();
        List<AltSolution> alt = altNote.entrySet().stream()
                .map(e -> new AltSolution(e.getValue(), altFiles.getOrDefault(e.getKey(), List.of()))).toList();

        DevDraftDto d = new DevDraftDto(t.getTitle(), t.getSummary(), t.getCode(), t.getCategory(), lines(t.getDescription()),
                lines(t.getRequirements()), answer, visible, hidden, solution, t.getDifficulty(), form.competencies(),
                convert(details.path("trapKeywords"), new TypeReference<List<String>>() {}), wrong,
                details.path("taskFollowUp").isTextual() ? details.path("taskFollowUp").asText() : null, alt,
                convert(details.path("judgmentPoints"), new TypeReference<List<DevDraftDto.JudgmentPoint>>() {}),
                convert(details.path("hiddenFlaws"), new TypeReference<List<DevDraftDto.HiddenFlaw>>() {}));
        CommandListDto commands = convert(details.path("commandList"), new TypeReference<CommandListDto>() {});
        if (commands != null) {
            d = withOutput(d, commands, casePlans(rows, details)).withTicket(convert(settings.path("ticket"), new TypeReference<com.pair.domain.task.dto.TicketDto>() {}));
        }
        return new Restored(t, form, d);
    }

    /**
     * 출력 비교형: report 의 명령 목록·사례 계획에 사례 파일의 입력·기대 출력을 채워 붙인다. 사례 파일은 이미 files(공개)·hiddenTests(숨김)에 있으니
     * 파일은 그대로 두고 칸만 채운다
     */
    private static DevDraftDto withOutput(DevDraftDto d, CommandListDto commands, List<OutputCaseDto> plans) {
        Map<String, String> byPath = new java.util.HashMap<>();
        d.files().forEach(f -> byPath.put(f.path(), f.content()));
        d.hiddenTests().forEach(f -> byPath.put(f.path(), f.content()));
        List<OutputCaseDto> cases = (plans == null ? List.<OutputCaseDto>of() : plans).stream().map(c -> new OutputCaseDto(c.name(), c.target(), c.targetsFlaw(), c.basis(),
                byPath.get(OutputCaseService.CASES_DIR + c.name() + ".in"), byPath.get(OutputCaseService.CASES_DIR + c.name() + ".out"), c.plan())).toList();
        DevDraftDto bare = new DevDraftDto(d.title(), d.summary(), d.code(), d.category(), d.description(), d.requirements(), d.answer(), List.of(), d.hiddenTests(),
                d.solution(), d.difficulty(), d.competencies(), d.trapKeywords(), d.wrongFixes(), d.taskFollowUp(), d.altSolutions(), d.judgmentPoints(), d.hiddenFlaws());
        return bare.withOutput(commands, cases, d.files(), d.hiddenTests());
    }

    /** 사례 계획: 숨김 _gen/cases.json(번호 이름 → 계획 의미), 없으면(이전에 만든 과제) report 의 outputCases */
    private List<OutputCaseDto> casePlans(List<TaskFile> rows, JsonNode details) {
        String saved = find(rows, GeneratedTaskRepository.CASES_PATH);
        JsonNode n = saved == null ? details.path("outputCases") : readJson(saved);
        return convert(n, new TypeReference<List<OutputCaseDto>>() {});
    }

    /** 폴더 번호(1, 2, … 10)를 숫자로 비교해 저장 순서를 되살린다 */
    private static final java.util.Comparator<String> NUMERIC = java.util.Comparator.comparingInt(Integer::parseInt);

    private static void collect(String rest, String content, String textName, Map<String, String> texts, Map<String, List<FileDraft>> fileMap) {
        int slash = rest.indexOf('/');
        if (slash < 0) return;
        String n = rest.substring(0, slash);
        String name = rest.substring(slash + 1);
        if (name.equals(textName)) texts.put(n, content);
        else fileMap.computeIfAbsent(n, k -> new ArrayList<>()).add(new FileDraft(stripTxt(name), content));
    }

    private static String stripTxt(String path) {
        return path.endsWith(".txt") ? path.substring(0, path.length() - 4) : path;
    }

    private static List<String> lines(String s) {
        return s == null || s.isEmpty() ? List.of() : List.of(s.split("\n", -1));
    }

    private static String find(List<TaskFile> rows, String path) {
        return rows.stream().filter(f -> path.equals(f.getPath())).map(TaskFile::getContent).findFirst().orElse(null);
    }

    private JsonNode readJson(String text) {
        try {
            return text == null || text.isBlank() ? json.createObjectNode() : json.readTree(text);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return json.createObjectNode();
        }
    }

    /** report.json 의 form 이 있으면 그것을, 없으면 과제 행에서 맞춰 만든다(검사에는 minutes·usage 만 쓰인다) */
    private TaskGenRequest form(Task t, JsonNode report, JsonNode settings) {
        TaskGenRequest saved = report.has("form") ? convert(report.path("form"), new TypeReference<TaskGenRequest>() {}) : null;
        if (saved != null && saved.minutes() != null && saved.usage() != null) return saved;
        List<String> competencies = TaskGenRequest.pickCompetencies(convert(settings.path("competencies"), new TypeReference<List<String>>() {}));
        return new TaskGenRequest("DEV", t.getTitle(), "", t.getUsage().name(), t.getTimeLimitMin(), competencies);
    }

    private <T> T convert(JsonNode n, TypeReference<T> type) {
        return n == null || n.isMissingNode() || n.isNull() ? null : json.convertValue(n, type);
    }
}
