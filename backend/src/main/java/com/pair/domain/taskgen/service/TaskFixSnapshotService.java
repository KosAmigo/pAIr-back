package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixEvalSetDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import com.pair.global.error.BadRequestException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 저장된 과제를 과제 수정 워크플로가 읽는 사본(TaskFixTaskDto JSON, 파일 이름 {과제 코드}.json)으로 내보내는 관리자용 실행 도구. DB 는 읽기만 한다. 사용법:
 * <pre>
 * ./gradlew exportTaskFixSnapshots --args="--out ../pilot-data/taskfix-snapshots --set src/test/resources/taskfix/eval-18.json"
 * ./gradlew exportTaskFixSnapshots --args="--out ../pilot-data/taskfix-snapshots 과제코드1 과제코드2"
 * </pre>
 * 접속 값은 application-secret.yml 에서 읽는다(출력하지 않는다). 글은 DB 에 남아 있는 것을 그대로 쓴다:
 * 비개발 문서는 document_pages(쪽별 글, PDF 로 만들 때 쓴 글), 개발 문서는 task_files.content, 설명, 요구사항, 문항 문구는 tasks, task_questions.
 * 개발 과제는 base_task_id 로 묶인 언어판마다 같은 경로의 글을 담는다
 */
@Slf4j
@SuppressWarnings("java:S2077") // 표·칸 이름은 상수, 값은 모두 바인딩 변수
public class TaskFixSnapshotService {

    private static final Pattern DEV_DOC = Pattern.compile("(?i)docs/.+\\.(md|txt)|.+\\.md");
    private static final Pattern CODE_NAME = Pattern.compile("[\\w.-]+");
    private static final Map<String, String> SUFFIX_LANGUAGE = Map.of("py", "PYTHON", "cpp", "CPP", "java", "JAVA");

    private final JdbcTemplate db;
    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public TaskFixSnapshotService(JdbcTemplate db) {
        this.db = db;
    }

    /** 과제 코드(기준 과제) 하나의 사본. 없는 코드면 null */
    public TaskFixTaskDto build(String code) {
        List<Map<String, Object>> found = db.queryForList("select task_id, track, description, requirements, base_task_id from tasks where code = ?", code);
        if (found.isEmpty()) return null;
        Map<String, Object> t = found.getFirst();
        long id = ((Number) t.get("task_id")).longValue();
        String track = (String) t.get("track");
        boolean dev = "DEV".equals(track);
        List<TaskFixDocDto> docs = new ArrayList<>();
        Set<String> paths = new LinkedHashSet<>();

        String description = text(t.get("description"));
        if (!description.isBlank()) docs.add(new TaskFixDocDto(TaskFixDocDto.DESCRIPTION, "", null, List.of(description)));
        List<String> requirements = description(text(t.get("requirements")));
        if (!requirements.isEmpty()) docs.add(new TaskFixDocDto(TaskFixDocDto.REQUIREMENTS, "", null, requirements));
        for (Map<String, Object> q : db.queryForList("select question_id, content from task_questions where task_id = ? and stage = 'TASK' and active = true order by seq", id)) {
            docs.add(new TaskFixDocDto(TaskFixDocDto.QUESTION_PREFIX + q.get("question_id"), "", null, List.of(text(q.get("content")))));
        }

        Map<String, String> members = new LinkedHashMap<>();
        members.put(code, dev ? "JAVA" : "");
        if (dev) {
            for (Map<String, Object> v : db.queryForList("select code, description, requirements from tasks where base_task_id = ? order by task_id", id)) {
                String vc = (String) v.get("code");
                String suffix = vc.substring(vc.lastIndexOf('-') + 1);
                String language = SUFFIX_LANGUAGE.getOrDefault(suffix, suffix.toUpperCase(java.util.Locale.ROOT));
                members.put(vc, language);
                // 언어판마다 설명, 요구사항이 따로 있다(인자 이름, 시그니처가 언어판 규칙이라 같지 않다)
                if (docs.stream().anyMatch(d -> d.language().isEmpty() && d.pseudo() && !d.path().startsWith(TaskFixDocDto.QUESTION_PREFIX))) {
                    docs.replaceAll(d -> d.language().isEmpty() && (d.path().equals(TaskFixDocDto.DESCRIPTION) || d.requirements()) ? new TaskFixDocDto(d.path(), "JAVA", null, d.pages()) : d);
                }
                String versionDescription = text(v.get("description"));
                if (!versionDescription.isBlank()) docs.add(new TaskFixDocDto(TaskFixDocDto.DESCRIPTION, language, null, List.of(versionDescription)));
                List<String> versionRequirements = description(text(v.get("requirements")));
                if (!versionRequirements.isEmpty()) docs.add(new TaskFixDocDto(TaskFixDocDto.REQUIREMENTS, language, null, versionRequirements));
            }
        }
        for (var m : members.entrySet()) docs.addAll(fileDocs(m.getKey(), m.getValue(), dev, m.getKey().equals(code) ? paths : new LinkedHashSet<>()));

        Map<String, List<String>> sources = new LinkedHashMap<>();
        for (Map<String, Object> r : db.queryForList("select s.question_id, f.path from question_sources s join task_questions q on q.question_id = s.question_id "
                + "join task_files f on f.task_file_id = s.task_file_id where q.task_id = ? order by s.question_id, f.path", id)) {
            sources.computeIfAbsent(String.valueOf(r.get("question_id")), k -> new ArrayList<>()).add((String) r.get("path"));
        }
        return new TaskFixTaskDto(code, track, docs, sources, new ArrayList<>(paths), List.of());
    }

    private List<TaskFixDocDto> fileDocs(String code, String language, boolean dev, Set<String> allPaths) {
        List<TaskFixDocDto> out = new ArrayList<>();
        for (Map<String, Object> f : db.queryForList("select f.task_file_id, f.path, f.content, f.visibility from task_files f join tasks t on t.task_id = f.task_id where t.code = ? order by f.path", code)) {
            String path = (String) f.get("path");
            if ("HIDDEN".equals(f.get("visibility"))) continue;
            allPaths.add(path);
            List<String> pages = db.queryForList("select text from document_pages where task_file_id = ? order by page_no", String.class, f.get("task_file_id"));
            if (pages.isEmpty() && dev && DEV_DOC.matcher(path).matches() && f.get("content") != null) pages = List.of(text(f.get("content")));
            if (pages.isEmpty()) {
                if (!dev && path.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) log.warn("{}: {} 에 쪽별 글(document_pages)이 없어 건너뜁니다", code, path);
                continue;
            }
            out.add(new TaskFixDocDto(path, language, dev ? null : DocKindService.guess(path.substring(path.lastIndexOf('/') + 1)), pages));
        }
        return out;
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString();
    }

    private static List<String> description(String joined) {
        return joined.lines().filter(l -> !l.isBlank()).toList();
    }

    /** 평가 세트에 나오는 과제 코드(중복 없이, 순서대로) */
    public static List<String> codesOf(TaskFixEvalSetDto set) {
        return set.cases().stream().map(c -> c.taskCode()).distinct().toList();
    }

    /** 사본을 {dir}/{과제 코드}.json 으로 쓴다. 쓴 파일, 없는 과제면 null */
    public Path write(Path dir, String code) throws java.io.IOException {
        if (!CODE_NAME.matcher(code).matches()) throw new BadRequestException("과제 코드 모양이 맞지 않습니다: " + code);
        TaskFixTaskDto task = build(code);
        if (task == null) return null;
        Files.createDirectories(dir);
        Path file = dir.resolve(code + ".json");
        mapper.writeValue(file.toFile(), task);
        return file;
    }

    public static void main(String[] args) throws Exception {
        List<String> codes = new ArrayList<>();
        Map<String, String> opt = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--")) opt.put(args[i], args[++i]);
            else codes.add(args[i]);
        }
        if (opt.containsKey("--set")) {
            codes.addAll(codesOf(PlainJsonService.MAPPER.readValue(Path.of(opt.get("--set")).toFile(), TaskFixEvalSetDto.class)));
        }
        if (codes.isEmpty() || !opt.containsKey("--out")) {
            log.error("사용법: exportTaskFixSnapshots --args=\"--out <폴더> [--set <평가 세트 json>] [과제 코드...]\"");
            return;
        }
        StandardEnvironment env = TaskTransferService.loadEnvironment();
        DriverManagerDataSource rds = new DriverManagerDataSource(env.resolveRequiredPlaceholders("${spring.datasource.url}"),
                env.resolveRequiredPlaceholders("${spring.datasource.username}"), env.resolveRequiredPlaceholders("${spring.datasource.password}"));
        TaskFixSnapshotService svc = new TaskFixSnapshotService(new JdbcTemplate(rds));
        for (String code : new LinkedHashSet<>(codes)) {
            Path file = svc.write(Path.of(opt.get("--out")), code);
            if (file == null) log.warn("{}: DB 에 없는 과제입니다", code);
            else {
                TaskFixTaskDto t = svc.build(code);
                log.info("{} -> {} (글 {}덩어리, 근거 {}문항, 파일 {}개)", code, file, t.docs().size(), t.questionSources().size(), t.filePaths().size());
            }
        }
    }
}
