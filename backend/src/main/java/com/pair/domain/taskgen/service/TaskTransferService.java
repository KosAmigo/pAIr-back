package com.pair.domain.taskgen.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.task.entity.Task;
import com.pair.global.error.BadRequestException;
import com.pair.domain.taskgen.dto.TaskTransferDto;
import com.pair.infra.storage.LocalTaskFileStorage;
import com.pair.infra.storage.S3TaskFileStorage;
import com.pair.infra.storage.TaskFileStorage;

import lombok.extern.slf4j.Slf4j;

/**
 * 로컬 DB 의 생성 과제를 공용 RDS 와 S3 로 옮기는 관리자용 실행 도구(서버가 아니라 별도 실행). 사용법:
 * <pre>
 * ./gradlew transferTasks --args="--admin-id 1 --dry-run 과제코드1 과제코드2"
 * ./gradlew transferTasks --args="--admin-id 1 --local-files C:/경로/pAIr-back/pilot-data 과제코드1"
 * </pre>
 * 입력은 기준 과제 code 또는 id(언어판은 자동으로 같이 옮김). RDS 접속 값은 application-secret.yml 에서 읽는다.
 * 옵션: --admin-id(RDS 쪽 작성자 user_id, 필수) --dry-run(쓰지 않고 행 수와 파일 수만) --local-url --local-user --local-password --local-files.
 * 같은 code 가 RDS 에 있으면 건너뛴다. 옮긴 과제는 숨김(HIDDEN)이고 id 는 RDS 가 새로 정한다.
 * 안 옮기는 것: 생성 작업 기록(task_gen_jobs, task_gen_calls), 비용, 응시, 별점, 신고, 실력 점수.
 */
@Slf4j
@SuppressWarnings("java:S2077") // 표·칸 이름은 상수, 값은 모두 바인딩 변수
public class TaskTransferService {

    private record Table(String name, String pk) {}

    /** 옮기는 표와 순서. pk 는 새로 받는 번호 칸(없으면 null) */
    private static final Table TASKS = new Table("tasks", "task_id");
    private static final Table FILES = new Table("task_files", "task_file_id");
    private static final Table PAGES = new Table("document_pages", null);
    private static final Table CHUNKS = new Table("document_chunks", "chunk_id");
    private static final Table QUESTIONS = new Table("task_questions", "question_id");
    private static final Table CHOICES = new Table("question_choices", "choice_id");
    private static final Table KEYS = new Table("short_answer_keys", "answer_key_id");
    private static final Table SOURCES = new Table("question_sources", null);
    private static final List<Table> ORDER = List.of(TASKS, FILES, PAGES, CHUNKS, QUESTIONS, CHOICES, KEYS, SOURCES);

    private static final String FILE_IDS = "select task_file_id from task_files where task_id in (%s)";
    private static final String QUESTION_IDS = "select question_id from task_questions where task_id in (%s)";

    private final JdbcTemplate source;
    private final JdbcTemplate target;
    private final TransactionTemplate tx;
    private final TaskFileStorage sourceFiles;
    private final TaskFileStorage targetFiles;

    public TaskTransferService(JdbcTemplate source, JdbcTemplate target, PlatformTransactionManager targetTx,
            TaskFileStorage sourceFiles, TaskFileStorage targetFiles) {
        this.source = source;
        this.target = target;
        this.tx = new TransactionTemplate(targetTx);
        this.sourceFiles = sourceFiles;
        this.targetFiles = targetFiles;
    }

    /** 입력(code 또는 id) 하나당 과제 묶음 하나를 옮긴다. 한 묶음이 실패해도 다음 묶음은 계속한다 */
    public List<TaskTransferDto> transfer(List<String> inputs, long adminId, boolean dryRun) {
        if (!dryRun && count(target, "select count(*) from users where user_id = ?", adminId) == 0) {
            throw new BadRequestException("RDS 에 user_id " + adminId + " 가 없습니다. --admin-id 를 확인하세요.");
        }
        List<TaskTransferDto> out = new ArrayList<>();
        Set<Long> done = new LinkedHashSet<>();
        for (String input : inputs) {
            List<Map<String, Object>> found = findTask(input);
            if (found.isEmpty()) {
                out.add(new TaskTransferDto(input, TaskTransferDto.Status.SKIPPED, "로컬 DB 에 없는 과제입니다", Map.of(), 0));
                continue;
            }
            Map<String, Object> t = found.getFirst();
            long baseId = t.get("base_task_id") != null ? ((Number) t.get("base_task_id")).longValue() : ((Number) t.get("task_id")).longValue();
            if (!done.add(baseId)) continue;
            out.add(transferGroup(input, baseId, adminId, dryRun));
        }
        return out;
    }

    private List<Map<String, Object>> findTask(String input) {
        boolean numeric = input.matches("\\d{1,18}");
        return numeric
                ? source.queryForList("select task_id, base_task_id from tasks where task_id = ?", Long.parseLong(input))
                : source.queryForList("select task_id, base_task_id from tasks where code = ?", input);
    }

    private TaskTransferDto transferGroup(String input, long baseId, long adminId, boolean dryRun) {
        List<Map<String, Object>> members = source.queryForList(
                "select task_id, code, parent_task_id from tasks where task_id = ? or base_task_id = ? order by (case when task_id = ? then 0 else 1 end), task_id",
                baseId, baseId, baseId);
        String baseCode = (String) members.getFirst().get("code");
        if (members.stream().anyMatch(m -> m.get("parent_task_id") != null)) {
            return skipped(baseCode, "실전 복사본(parent_task_id)은 옮기지 않습니다. 원본 과제를 옮기세요");
        }
        List<String> codes = members.stream().map(m -> (String) m.get("code")).toList();
        List<String> existing = target.queryForList("select code from tasks where code in (" + marks(codes.size()) + ")", String.class, codes.toArray());
        if (!existing.isEmpty()) {
            return skipped(baseCode, "RDS 에 같은 code 가 이미 있어 건너뜁니다: " + existing);
        }
        List<Long> oldIds = members.stream().map(m -> ((Number) m.get("task_id")).longValue()).toList();
        try {
            return dryRun ? plan(baseCode, oldIds) : move(baseCode, oldIds, adminId);
        } catch (RuntimeException e) {
            log.warn("과제 {} 옮기기 실패: {}", input, e.toString());
            return new TaskTransferDto(baseCode, TaskTransferDto.Status.FAILED, e.getMessage() == null ? e.toString() : e.getMessage(), Map.of(), 0);
        }
    }

    private static TaskTransferDto skipped(String code, String message) {
        return new TaskTransferDto(code, TaskTransferDto.Status.SKIPPED, message, Map.of(), 0);
    }

    private TaskTransferDto plan(String baseCode, List<Long> oldIds) {
        List<Long> ids = oldIds;
        Map<String, Integer> rows = new LinkedHashMap<>();
        for (Table t : ORDER) rows.put(t.name(), (int) count(source, "select count(*) from " + t.name() + " where " + where(t, ids.size()), ids.toArray()));
        List<String> keys = fileKeys(ids);
        long missing = keys.stream().filter(k -> sourceFiles.get(k).isEmpty()).count();
        String msg = missing == 0 ? "옮길 수 있습니다 (쓰지 않음)" : "로컬 파일 " + missing + "개가 없어 실제 실행은 실패합니다";
        return new TaskTransferDto(baseCode, TaskTransferDto.Status.DRY_RUN, msg, rows, keys.size());
    }

    private TaskTransferDto move(String baseCode, List<Long> oldIds, long adminId) {
        List<Long> ids = oldIds;
        List<String> uploaded = new ArrayList<>();
        try {
            return tx.execute(status -> {
                Map<Long, Long> taskMap = new LinkedHashMap<>();
                Map<Long, Long> fileMap = new LinkedHashMap<>();
                Map<Long, Long> questionMap = new LinkedHashMap<>();
                Map<String, Integer> rows = new LinkedHashMap<>();
                long baseOld = oldIds.getFirst();

                rows.put(TASKS.name(), copy(TASKS, ids, taskMap, r -> {
                    r.put("created_by", adminId);
                    r.put("status", Task.Status.HIDDEN.name());
                    r.put("published_at", null);
                    r.put("base_task_id", null);
                    r.put("parent_task_id", null);
                }));
                for (Long old : oldIds) {
                    if (old != baseOld) target.update("update tasks set base_task_id = ? where task_id = ?", taskMap.get(baseOld), taskMap.get(old));
                }
                rows.put(FILES.name(), copy(FILES, ids, fileMap, r -> {
                    long newTask = taskMap.get(((Number) r.get("task_id")).longValue());
                    r.put("task_id", newTask);
                    String key = (String) r.get("storage_key");
                    if (key != null) r.put("storage_key", upload(key, newTask, uploaded));
                }));
                rows.put(PAGES.name(), copy(PAGES, ids, null, r -> r.put("task_file_id", fileMap.get(((Number) r.get("task_file_id")).longValue()))));
                rows.put(CHUNKS.name(), copy(CHUNKS, ids, null, r -> r.put("task_file_id", fileMap.get(((Number) r.get("task_file_id")).longValue()))));
                rows.put(QUESTIONS.name(), copy(QUESTIONS, ids, questionMap, r -> r.put("task_id", taskMap.get(((Number) r.get("task_id")).longValue()))));
                Consumer<Map<String, Object>> byQuestion = r -> r.put("question_id", questionMap.get(((Number) r.get("question_id")).longValue()));
                rows.put(CHOICES.name(), copy(CHOICES, ids, null, byQuestion));
                rows.put(KEYS.name(), copy(KEYS, ids, null, byQuestion));
                rows.put(SOURCES.name(), copy(SOURCES, ids, null, r -> {
                    byQuestion.accept(r);
                    r.put("task_file_id", fileMap.get(((Number) r.get("task_file_id")).longValue()));
                }));
                return new TaskTransferDto(baseCode, TaskTransferDto.Status.MOVED, "옮겼습니다(숨김 상태)", rows, uploaded.size());
            });
        } catch (RuntimeException e) {
            for (String key : uploaded) {
                try {
                    targetFiles.delete(key);
                } catch (RuntimeException ex) {
                    log.warn("옮기기 실패 뒤 S3 파일 {} 을 지우지 못했습니다: {}", key, ex.toString());
                }
            }
            throw e;
        }
    }

    /** 로컬 파일을 읽어 새 과제 번호의 키로 S3 에 올린다. 키 끝 순번은 그대로 둔다 */
    private String upload(String oldKey, long newTaskId, List<String> uploaded) {
        byte[] bytes = sourceFiles.get(oldKey).orElseThrow(() -> new IllegalStateException("로컬에 파일이 없습니다: " + oldKey));
        String name = oldKey.substring(oldKey.lastIndexOf('/') + 1);
        int index = Integer.parseInt(name.substring(0, name.indexOf('.')));
        String key = TaskFileStorage.keyOf(newTaskId, index);
        targetFiles.put(key, bytes);
        uploaded.add(key);
        return key;
    }

    private List<String> fileKeys(List<Long> ids) {
        return source.queryForList("select storage_key from task_files where task_id in (" + marks(ids.size()) + ") and storage_key is not null", String.class, ids.toArray());
    }

    /** 한 표의 행을 읽어 고친 뒤 RDS 에 넣는다. pk 가 있으면 새 번호를 받아 idMap(옛 번호 → 새 번호)에 적는다 */
    private int copy(Table t, List<Long> ids, Map<Long, Long> idMap, Consumer<Map<String, Object>> fix) {
        List<Map<String, Object>> rows = source.query("select * from " + t.name() + " where " + where(t, ids.size()) + orderBy(t), rs -> {
            List<Map<String, Object>> list = new ArrayList<>();
            ResultSetMetaData md = rs.getMetaData();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= md.getColumnCount(); i++) row.put(md.getColumnLabel(i).toLowerCase(java.util.Locale.ROOT), rs.getObject(i));
                list.add(row);
            }
            return list;
        }, ids.toArray());
        for (Map<String, Object> row : rows) {
            Long oldId = t.pk() == null ? null : ((Number) row.get(t.pk())).longValue();
            if (t.pk() != null) row.remove(t.pk());
            fix.accept(row);
            Long newId = insert(t, row);
            if (idMap != null && oldId != null) idMap.put(oldId, newId);
        }
        return rows.size();
    }

    private Long insert(Table t, Map<String, Object> row) {
        List<String> cols = new ArrayList<>(row.keySet());
        String sql = "insert into " + t.name() + " (" + String.join(",", cols) + ") values (" + "?,".repeat(cols.size() - 1) + "?)";
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        target.update(con -> {
            PreparedStatement ps = t.pk() == null ? con.prepareStatement(sql) : con.prepareStatement(sql, new String[] {t.pk()});
            for (int i = 0; i < cols.size(); i++) ps.setObject(i + 1, row.get(cols.get(i)));
            return ps;
        }, keys);
        return t.pk() == null ? null : keys.getKey().longValue();
    }

    private static String orderBy(Table t) {
        return t.pk() == null ? "" : " order by " + t.pk();
    }

    private static String where(Table t, int idCount) {
        String marks = marks(idCount);
        if (t == TASKS || t == FILES || t == QUESTIONS) return "task_id in (" + marks + ")";
        if (t == PAGES || t == CHUNKS) return "task_file_id in (" + FILE_IDS.formatted(marks) + ")";
        return "question_id in (" + QUESTION_IDS.formatted(marks) + ")";
    }

    /** 값은 모두 바인딩 변수로 넘긴다. 표 이름은 위의 상수만 쓴다 */
    private static String marks(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }

    private static long count(JdbcTemplate db, String sql, Object... args) {
        Long n = db.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    // ───────── 실행 ─────────

    public static void main(String[] args) throws Exception {
        List<String> inputs = new ArrayList<>();
        Map<String, String> opt = new LinkedHashMap<>();
        boolean dryRun = false;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--dry-run")) dryRun = true;
            else if (args[i].startsWith("--")) opt.put(args[i], args[++i]);
            else inputs.add(args[i]);
        }
        if (inputs.isEmpty() || (!dryRun && !opt.containsKey("--admin-id"))) {
            log.error("사용법: transferTasks --args=\"--admin-id <RDS user_id> [--dry-run] [--local-files <pilot-data 경로>] <과제 code 또는 id>...\"");
            return;
        }
        StandardEnvironment env = loadEnvironment();
        DriverManagerDataSource rds = new DriverManagerDataSource(env.resolveRequiredPlaceholders("${spring.datasource.url}"),
                env.resolveRequiredPlaceholders("${spring.datasource.username}"), env.resolveRequiredPlaceholders("${spring.datasource.password}"));
        DriverManagerDataSource local = new DriverManagerDataSource(opt.getOrDefault("--local-url", "jdbc:postgresql://localhost:5433/pair"),
                opt.getOrDefault("--local-user", "postgres"), opt.getOrDefault("--local-password", "pairlocal"));
        TaskFileStorage localFiles = new LocalTaskFileStorage(Path.of(opt.getOrDefault("--local-files", "pilot-data")));
        TaskFileStorage s3 = new S3TaskFileStorage(env.resolveRequiredPlaceholders("${pair.exam.s3.bucket}"),
                env.resolvePlaceholders("${pair.exam.s3.region:ap-northeast-2}"), "", "",
                first(env, "AWS_ACCESS_KEY_ID", "AWS_ACCESS_KEY"), first(env, "AWS_SECRET_ACCESS_KEY", "AWS_SECRET"));
        TaskTransferService svc = new TaskTransferService(new JdbcTemplate(local), new JdbcTemplate(rds), new DataSourceTransactionManager(rds), localFiles, s3);
        for (TaskTransferDto r : svc.transfer(inputs, opt.containsKey("--admin-id") ? Long.parseLong(opt.get("--admin-id")) : 0, dryRun)) {
            log.info("{} [{}] {} 행={} 파일={}", r.code(), r.status(), r.message(), r.rows(), r.files());
        }
    }

    private static String first(StandardEnvironment env, String... names) {
        for (String n : names) {
            String v = env.getProperty(n);
            if (v != null && !v.isBlank()) return v;
        }
        return "";
    }

    /** 환경 변수 → application-secret.yml → application.yml 순서로 값을 찾는다(서버와 같은 순서) */
    private static StandardEnvironment loadEnvironment() throws Exception {
        StandardEnvironment env = new StandardEnvironment();
        YamlPropertySourceLoader yaml = new YamlPropertySourceLoader();
        for (String f : List.of("application-secret.yml", "../application-secret.yml")) {
            if (!Files.exists(Path.of(f))) continue;
            for (PropertySource<?> ps : yaml.load("secret:" + f, new FileSystemResource(f))) env.getPropertySources().addLast(ps);
            break;
        }
        for (PropertySource<?> ps : yaml.load("application", new ClassPathResource("application.yml"))) env.getPropertySources().addLast(ps);
        return env;
    }
}
