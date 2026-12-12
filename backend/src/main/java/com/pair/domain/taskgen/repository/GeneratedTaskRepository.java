package com.pair.domain.taskgen.repository;

import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.task.dto.DeliverableDto;
import com.pair.domain.taskgen.service.DeliverableService;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.OutputCaseDto;
import com.pair.domain.taskgen.dto.LanguageVariantDto;
import com.pair.domain.taskgen.service.BizCheckService;
import com.pair.domain.taskgen.service.PdfHtmlService;
import com.pair.domain.taskgen.service.PdfService;
import com.pair.domain.taskgen.service.JobCallService;
import com.pair.domain.taskgen.service.TaskGeneratorService;
import com.pair.domain.taskgen.service.TranslationService;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.infra.sandbox.SourceLanguage;
import com.pair.infra.storage.TaskFileStorage;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import com.pair.domain.task.exception.TaskNotFoundException;
import com.pair.domain.taskgen.exception.TaskGenReportNotFoundException;
import java.util.Optional;

import java.sql.SQLException;
import java.util.function.IntFunction;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.task.entity.DocumentPage;
import com.pair.domain.task.repository.DocumentPageRepository;
import com.pair.domain.task.entity.QuestionChoice;
import com.pair.domain.task.repository.QuestionChoiceRepository;
import com.pair.domain.task.entity.QuestionSource;
import com.pair.domain.task.repository.QuestionSourceRepository;
import com.pair.domain.task.entity.ShortAnswerKey;
import com.pair.domain.task.repository.ShortAnswerKeyRepository;
import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.entity.TaskQuestion;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.entity.Task;
import com.pair.infra.sandbox.OutputCases;
import com.pair.domain.task.repository.TaskRepository;

/**
 * 생성한 과제를 DB 에 한 트랜잭션으로 저장한다 (tasks, task_files, task_questions).
 * 중간에 실패하면 과제가 반쯤 남지 않는다. 저장된 과제는 검수 전(HIDDEN)이다.
 * 파일 경로 규칙은 order-deadlock 시드(V6)와 같다.
 * - 시작 코드, 공개 테스트: 그대로(src/…, test/…), VISIBLE
 * - 숨은 테스트: 앞의 test/ 를 뗀 경로(shop/HiddenXTest.java), HIDDEN. 채점이 hidden/ 을 붙여 컴파일한다
 * - 정답 설명: answer.md, HIDDEN
 * - 확인 결과 _gen/report.json, 정답 코드 _gen/solution/…, HIDDEN. 정답 코드는 채점 때 .java 로 컴파일되면 클래스가
 *   겹치므로 끝에 .txt 를 붙여 둔다
 */
@Component
public class GeneratedTaskRepository {

    public static final String REPORT_PATH = "_gen/report.json";
    /** 출력 비교형 사례 계획(번호 이름 → 무엇을 보는지, 결함 겨냥, 근거, 모델이 지은 이름). 검수용 숨김. 사례 파일 이름은 번호만 쓴다 */
    public static final String CASES_PATH = "_gen/cases.json";
    public static final String SOLUTION_DIR = "_gen/solution/";

    /** DEV 과제 공통 후속 질문 (order-deadlock 시드와 같은 문구) */
    public static final List<String> DEV_FOLLOW_UPS = List.of(
            "AI 답변 중 그대로 믿지 않고 직접 확인한 것은 무엇이고, 어떻게 확인했나요? (예: 테스트 실행, 로그 대조)",
            "AI가 제안한 내용 중 채택하지 않은 것이 있다면 무엇이고, 이유는 무엇인가요?",
            "동료가 같은 결과를 얻으려면 AI에게 어떤 지시를 어떤 순서로 주면 되나요?");

    /** BIZ 과제 공통 후속 질문 앞 2개. 3번째는 과제마다 만든 질문 */
    public static final List<String> BIZ_FOLLOW_UPS = List.of(
            "AI 답변 중 그대로 믿지 않고 직접 확인한 것은 무엇이고, 어떻게 확인했나요? (예: 자료 숫자 다시 계산, 문서끼리 대조)",
            "AI가 제안한 내용 중 채택하지 않은 것이 있다면 무엇이고, 이유는 무엇인가요?");

    /** 공용 후속 질문 중 앞의 2개. 3번째는 과제마다 AI 가 만든 질문(Draft 의 taskFollowUp)을 쓴다 */
    private static final int COMMON_FOLLOW_UPS = 2;

    /** 검수자가 볼 수 있게 HIDDEN 으로 저장하는 그럴듯한 오답의 폴더 */
    public static final String SOLO_DIR = "_gen/solo/";
    public static final String WRONG_FIX_DIR = "_gen/wrong-fixes/";
    /** 정답과 구조가 다른 올바른 풀이(altSolutions). 검수자가 숨은 테스트가 공정한지 볼 수 있게 HIDDEN 으로 저장 */
    public static final String ALT_SOLUTION_DIR = "_gen/alt-solutions/";

    /** 60분 기준 d4 시점(분). 시간이 짧으면 비례해서 줄인다 */
    private static final List<Integer> D4_BASE = List.of(20, 30, 40, 50);

    public static List<Integer> d4Minutes(int minutes) {
        return D4_BASE.stream().map(m -> m * minutes / 60).toList();
    }

    private final TaskRepository records;
    private final TaskFileRepository files;
    private final TaskQuestionRepository questions;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final PdfService pdf;
    private final TaskFileStorage storage;
    private final QuestionChoiceRepository choices;
    private final ShortAnswerKeyRepository answerKeys;
    private final QuestionSourceRepository sources;
    private final DocumentPageRepository pages;
    private final TransactionTemplate tx;

    @SuppressWarnings("java:S9352") // 구현 빈은 @ConditionalOnProperty 로 하나만 등록된다
    public GeneratedTaskRepository(TaskRepository records, TaskFileRepository files,
            TaskQuestionRepository questions, JdbcTemplate jdbc, ObjectMapper json, Clock clock, PdfService pdf,
            TaskFileStorage storage, QuestionChoiceRepository choices, ShortAnswerKeyRepository answerKeys,
            QuestionSourceRepository sources, DocumentPageRepository pages, PlatformTransactionManager txManager) {
        this.tx = new TransactionTemplate(txManager);
        this.pdf = pdf;
        this.storage = storage;
        this.choices = choices;
        this.answerKeys = answerKeys;
        this.sources = sources;
        this.pages = pages;
        this.records = records;
        this.files = files;
        this.questions = questions;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    /** 저장하고 과제 code 를 돌려준다. code 가 겹치면 -2, -3 … 을 붙인다 */
    public String saveDev(TaskGenRequest form, DevDraftDto d, TaskGeneratorService.GenReport report, long adminId) {
        return saveDev(form, d, report, adminId, Map.of());
    }

    /** soloFiles: "AI 혼자 바로 풀림" 검사에서 AI 가 낸 풀이. 키는 "1/src/x/Y.java"(시도 번호/경로) */
    public String saveDev(TaskGenRequest form, DevDraftDto d, TaskGeneratorService.GenReport report, long adminId, Map<String, String> soloFiles) {
        return saveDev(form, d, report, adminId, soloFiles, List.of());
    }

    /**
     * variants: 같은 과제의 다른 언어판(Python·C++). 검사를 통과한 언어판만 기준 과제와 한 트랜잭션으로 저장한다(base_task_id 로 기준 과제를 가리킴).
     * 언어판도 기준 과제처럼 검수 전(HIDDEN)이라, 공개는 언어판마다 따로 한다
     */
    public String saveDev(TaskGenRequest form, DevDraftDto d, TaskGeneratorService.GenReport report, long adminId, Map<String, String> soloFiles,
            List<LanguageVariantDto> variants) {
        return withCodeRetry(attempt -> tx.execute(status -> saveDevOnce(form, d, report, adminId, soloFiles, variants, attempt)));
    }

    /** 한 번의 시도(= 한 트랜잭션). attempt 가 클수록 code 번호를 건너뛴다 */
    private String saveDevOnce(TaskGenRequest form, DevDraftDto d, TaskGeneratorService.GenReport report, long adminId,
            Map<String, String> soloFiles, List<LanguageVariantDto> variants, int attempt) {
        String code = uniqueCode(d.code(), d.title(), "dev-task", attempt);
        claimJob(code);
        Instant now = clock.instant();
        long id = nextTaskId();

        Task t = new Task(id, code, cut(d.title(), 200), "DEV", form.minutes(), form.usageValue(),
                Task.Status.HIDDEN, null, adminId, now);
        t.setCard(cut(orElse(d.summary(), d.title()), 200), cut(orElse(d.category(), "기능 구현"), 30), TaskGenRequest.difficultyOf(form.minutes()));
        t.setContent(String.join("\n", d.description()), String.join("\n", d.requirements()), settings(d, form, openFile(d), d.ticket()));
        records.save(t);

        List<TaskFile> rows = devRows(id, d);
        rows.add(file(id, REPORT_PATH, toJson(report), TaskFile.HIDDEN, true));
        // 정답 코드처럼 .java 로 컴파일되지 않게 끝에 .txt 를 붙인다
        soloFiles.forEach((path, content) -> rows.add(file(id, SOLO_DIR + path + ".txt", content, TaskFile.HIDDEN, true)));
        addAlternativeRows(rows, id, d);
        files.saveAll(distinctByPath(rows));
        saveDevFollowUps(id, d);
        for (LanguageVariantDto v : variants) {
            if (v.passed() && v.draft() != null) saveVariant(id, code, openFile(d), d.ticket(), form, v, adminId, now, attempt, Task.Status.HIDDEN, Map.of());
        }
        return code;
    }

    /** 같은 경로 행이 둘이면 뒤의 것만 남긴다(task_files 는 (task_id, path) 가 유니크라 중복이 있으면 저장이 통째로 실패한다). 처음 나온 순서는 유지 */
    static List<TaskFile> distinctByPath(List<TaskFile> rows) {
        Map<String, TaskFile> byPath = new LinkedHashMap<>();
        for (TaskFile r : rows) byPath.put(r.getPath(), r);
        return new ArrayList<>(byPath.values());
    }

    /** 시작 코드·공개 테스트(보임), 숨은 테스트(앞의 test/ 를 뗌) 또는 숨은 사례(cases/…), 정답 설명, 정답 코드 */
    private List<TaskFile> devRows(long id, DevDraftDto d) {
        List<TaskFile> rows = new ArrayList<>();
        // 출력 비교형: Main 과 공개 사례는 읽기 전용, 숨은 사례(cases/required_…, optional_…)는 경로 그대로 HIDDEN. 테스트형: 숨은 테스트는 앞의 test/ 를 뗀다
        for (var f : d.files()) rows.add(file(id, f.path(), f.content(), TaskFile.VISIBLE, d.outputTask() && (OutputCases.isFixed(f.path()) || OutputCases.isMaterial(f.path()))));
        for (var f : d.hiddenTests()) rows.add(file(id, f.path().startsWith("test/") ? f.path().substring("test/".length()) : f.path(), f.content(), TaskFile.HIDDEN, true));
        rows.add(file(id, "answer.md", d.answer(), TaskFile.HIDDEN, true));
        for (var f : d.solution()) rows.add(file(id, SOLUTION_DIR + f.path() + ".txt", f.content(), TaskFile.HIDDEN, true));
        if (d.outputTask()) {
            rows.add(file(id, CASES_PATH, toJson(d.cases().stream().map(OutputCaseDto::planOnly).toList()),
                    TaskFile.HIDDEN, true));
        }
        return rows;
    }

    /** 검수자용 오답·다른 풀이(HIDDEN). 정답 코드처럼 컴파일되지 않게 끝에 .txt 를 붙인다 */
    private void addAlternativeRows(List<TaskFile> rows, long id, DevDraftDto d) {
        if (d.wrongFixes() != null) {
            int n = 0;
            for (var w : d.wrongFixes()) {
                n++;
                String dir = WRONG_FIX_DIR + n + "/";
                rows.add(file(id, dir + "reason.md", orElse(w.reason(), "(이유 없음)"), TaskFile.HIDDEN, true));
                if (w.files() != null) for (var f : w.files()) rows.add(file(id, dir + f.path() + ".txt", f.content(), TaskFile.HIDDEN, true));
            }
        }
        if (d.altSolutions() != null) {
            int n = 0;
            for (var a : d.altSolutions()) {
                n++;
                String dir = ALT_SOLUTION_DIR + n + "/";
                rows.add(file(id, dir + "note.md", orElse(a.note(), "(설명 없음)"), TaskFile.HIDDEN, true));
                if (a.files() != null) for (var f : a.files()) rows.add(file(id, dir + f.path() + ".txt", f.content(), TaskFile.HIDDEN, true));
            }
        }
    }

    /** 앞의 공용 질문 2개 + 이 과제의 함정에 맞춘 질문. 맞춤 질문이 비었으면(검사 실패) 공용 3번째 문구를 쓴다 */
    private void saveDevFollowUps(long id, DevDraftDto d) {
        List<String> followUps = new ArrayList<>(DEV_FOLLOW_UPS.subList(0, COMMON_FOLLOW_UPS));
        followUps.add(d.taskFollowUp() == null || d.taskFollowUp().isBlank() ? DEV_FOLLOW_UPS.get(COMMON_FOLLOW_UPS) : d.taskFollowUp().strip());
        for (int i = 0; i < followUps.size(); i++) {
            questions.save(new TaskQuestion(id, TaskQuestion.FOLLOWUP, "ESSAY", i + 1, followUps.get(i)));
        }
    }

    /** 언어판 한 행: 기준 과제와 글·설정이 같고(번역하지 않음), 코드·숨은 테스트·정답은 그 언어 것이다. 기준 과제를 base_task_id 로 가리킨다 */
    private String saveVariant(long baseId, String baseCode, String baseOpen, Object baseTicket, TaskGenRequest form, LanguageVariantDto v, long adminId, Instant now, int attempt,
            Task.Status status, Map<String, Object> reportExtra) {
        DevDraftDto d = v.draft();
        String code = uniqueCode(baseCode + "-" + variantSuffix(v.language()), d.title(), "dev-task", attempt);
        long id = nextTaskId();
        Task t = new Task(id, code, cut(d.title(), 200), "DEV", form.minutes(), form.usageValue(), status, null, adminId, now);
        t.setCard(cut(orElse(d.summary(), d.title()), 200), cut(orElse(d.category(), "기능 구현"), 30), TaskGenRequest.difficultyOf(form.minutes()));
        t.setContent(String.join("\n", d.description()), String.join("\n", d.requirements()), settings(d, form, variantOpenFile(baseOpen, d), baseTicket));
        t.setBaseTaskId(baseId);
        records.save(t);
        List<TaskFile> rows = devRows(id, d);
        Map<String, Object> report = new LinkedHashMap<>(v.summary());
        report.putAll(reportExtra);
        rows.add(file(id, REPORT_PATH, toJson(report), TaskFile.HIDDEN, true));
        addAlternativeRows(rows, id, d);
        files.saveAll(distinctByPath(rows));
        saveDevFollowUps(id, d);
        return code;
    }

    /**
     * 이미 저장된 기준 과제에 언어판을 나중에 붙인다. 통과한 언어판만 한 트랜잭션으로 저장하고(하나라도 실패하면 전부 저장 안 함 — 호출하는 쪽이 확인),
     * 언어판 상태는 기준 과제 상태를 따른다. reportExtra 는 언어판 report.json 에 덧붙일 값(토큰 등). 저장한 언어판 code 목록을 돌려준다
     */
    public List<String> saveVariantsFor(String baseCode, TaskGenRequest form, List<LanguageVariantDto> variants, long adminId, Map<String, Object> reportExtra) {
        return withCodeRetryList(attempt -> tx.execute(status -> {
            Task base = records.findByCode(baseCode).orElseThrow(() -> new TaskNotFoundException(baseCode));
            Instant now = clock.instant();
            List<String> saved = new ArrayList<>();
            for (LanguageVariantDto v : variants) {
                if (!v.passed() || v.draft() == null) continue;
                saved.add(saveVariant(base.getId(), baseCode, baseOpenFile(base), baseTicket(base), form, v, adminId, now, attempt, base.getStatus(), reportExtra));
            }
            return saved;
        }));
    }

    /** 저장된 기준 과제의 settings 에서 처음 여는 파일을 읽는다. 읽지 못하면 null */
    private String baseOpenFile(Task base) {
        try {
            var open = json.readTree(base.getSettings()).get("openFile");
            return open == null || open.isNull() ? null : open.asText();
        } catch (com.fasterxml.jackson.core.JsonProcessingException | RuntimeException e) {
            return null;
        }
    }

    /** 저장된 기준 과제 settings 의 업무 티켓(언어판이 그대로 이어받는다). 없으면 null */
    private Object baseTicket(Task base) {
        try {
            var ticket = json.readTree(base.getSettings()).get("ticket");
            return ticket == null || ticket.isNull() ? null : ticket;
        } catch (com.fasterxml.jackson.core.JsonProcessingException | RuntimeException e) {
            return null;
        }
    }

    private List<String> withCodeRetryList(IntFunction<List<String>> attemptSave) {
        List<String> out = new ArrayList<>();
        withCodeRetry(attempt -> {
            out.clear();
            out.addAll(attemptSave.apply(attempt));
            return "";
        });
        return out;
    }

    /** 언어판 code 뒤에 붙는 짧은 이름: PYTHON → py, CPP → cpp */
    static String variantSuffix(String language) {
        return "PYTHON".equals(language) ? "py" : language.toLowerCase(java.util.Locale.ROOT);
    }

    /** 비개발 배점: 객관식 5점, 단답형 3점 */
    public static final int POINTS_SINGLE = 5;
    public static final int POINTS_SHORT = 3;

    /**
     * 비개발 과제를 저장한다 (한 트랜잭션). 파일 경로 규칙은 pricing-plan 시드(V6)와 같다.
     * 자료 CSV 는 그대로 VISIBLE, 기획안.md 는 제목만 있는 틀 VISIBLE, checklist.md 와 _gen/report.json 은 HIDDEN.
     * 문서는 PDF 로 만들어 저장소에 올리고(storage_key, content 비움) 쪽 글은 document_pages 에 넣는다.
     * DB 저장이 실패하면(롤백) 이미 올린 PDF 도 지운다.
     */
    public String saveBiz(TaskGenRequest form, BizDraftDto d, TaskGeneratorService.GenReport report, long adminId) {
        return withCodeRetry(attempt -> tx.execute(status -> saveBizOnce(form, d, report, adminId, attempt)));
    }

    /**
     * 문서 PDF 를 만든다. 글꼴에 없는 글자(한자 슬립 등)가 남아 있어 PDF 를 못 만들면 그 글자만 공백으로 바꿔 만든다:
     * 마지막 시도라도 저장 때 예외로 작업이 죽어 report 와 비용 기록이 사라지지 않게 한다(실패 검사 "PDF 글자 지원"은 report 에 남는다)
     */
    private PdfService.Result makeSafely(String title, List<String> pages) {
        try {
            return pdf.make(title, pages);
        } catch (IllegalArgumentException e) {
            return pdf.make(PdfHtmlService.withoutUnsupported(title), pages.stream().map(PdfHtmlService::withoutUnsupported).toList());
        }
    }

    private String saveBizOnce(TaskGenRequest form, BizDraftDto d, TaskGeneratorService.GenReport report, long adminId, int attempt) {
        List<String> uploaded = new ArrayList<>();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) uploaded.forEach(storage::delete);
                }
            });
        }
        String code = uniqueCode(d.code(), d.title(), "biz-task", attempt);
        claimJob(code);
        Instant now = clock.instant();
        long id = nextTaskId();
        DeliverableDto deliverable = d.deliverable() == null ? DeliverableDto.plan() : d.deliverable();

        Task t = new Task(id, code, cut(d.title(), 200), "BIZ", form.minutes(), form.usageValue(),
                Task.Status.HIDDEN, null, adminId, now);
        t.setCard(cut(orElse(d.summary(), d.title()), 200), cut(orElse(d.category(), "기획안 작성"), 30), TaskGenRequest.difficultyOf(form.minutes()));
        t.setContent(String.join("\n", d.description()), String.join("\n", d.requirements()), bizSettings(form, deliverable));
        records.save(t);

        Map<String, Long> fileIds = new LinkedHashMap<>();
        for (var f : d.csvFiles()) {
            TaskFile r = files.save(new TaskFile(id, f.path(), f.content(), "text/csv",
                    f.content().getBytes(StandardCharsets.UTF_8).length, TaskFile.VISIBLE, false));
            fileIds.put(f.path(), r.getId());
        }
        int n = 0;
        Map<String, PdfService.Result> madeByPath = new LinkedHashMap<>();
        for (var doc : d.documents()) {
            PdfService.Result made = makeSafely(BizCheckService.titleOf(doc.path()), doc.pages());
            madeByPath.put(doc.path(), made);
            String key = TaskFileStorage.keyOf(id, ++n);
            uploaded.add(key);
            storage.put(key, made.bytes());
            TaskFile r = new TaskFile(id, doc.path(), null, "application/pdf", made.bytes().length,
                    TaskFile.VISIBLE, true);
            r.setStorageKey(key);
            r = files.save(r);
            fileIds.put(doc.path(), r.getId());
            // 실제 PDF 쪽마다 나눈 글을 넣는다(AI 가 쓴 쪽은 섹션이라 PDF 에 이어 찍힌다)
            for (int i = 0; i < made.pageTexts().size(); i++) pages.save(new DocumentPage(r.getId(), i + 1, made.pageTexts().get(i)));
        }
        files.save(file(id, deliverable.file(), DeliverableService.template(deliverable, d.title()), TaskFile.VISIBLE, false));
        files.save(file(id, "checklist.md", d.checklist(), TaskFile.HIDDEN, true));
        files.save(file(id, REPORT_PATH, toJson(report), TaskFile.HIDDEN, true));

        int seq = 1;
        for (var q : d.questions()) {
            TaskQuestion qr = new TaskQuestion(id, "TASK", q.type().name(), seq++, q.content());
            qr.setPoints(q.type() == BizDraftDto.Type.SINGLE ? POINTS_SINGLE : POINTS_SHORT);
            qr = questions.save(qr);
            Long qid = qr.getId();
            if (q.type() == BizDraftDto.Type.SINGLE) {
                for (int i = 0; i < q.choices().size(); i++) {
                    choices.save(new QuestionChoice(qid, i + 1, q.choices().get(i).content(), q.choices().get(i).correct()));
                }
            } else {
                for (String a : new LinkedHashSet<>(q.accepted().stream().map(String::strip).toList())) {
                    answerKeys.save(new ShortAnswerKey(qid, a));
                }
            }
            Map<Long, String> pagesByFile = new LinkedHashMap<>();
            for (var s : q.sources()) {
                PdfService.Result made = madeByPath.get(s.path()); // 문서 근거는 AI 가 센 쪽(섹션) 번호라 실제 PDF 쪽 번호로 바꾼다. CSV 는 그대로
                String pg = s.pages() == null ? "" : s.pages().strip();
                pagesByFile.merge(fileIds.get(s.path()), made == null ? pg : made.actualPages(pg), (a, b) -> a.isEmpty() ? b : a + "," + b);
            }
            pagesByFile.forEach((fileId, pg) -> sources.save(new QuestionSource(qid, fileId, pg.isEmpty() ? null : cut(pg, 50))));
        }
        for (int i = 0; i < d.followUps().size(); i++) {
            questions.save(new TaskQuestion(id, TaskQuestion.FOLLOWUP, "ESSAY", i + 1, d.followUps().get(i)));
        }
        return code;
    }

    private String bizSettings(TaskGenRequest form, DeliverableDto deliverable) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("openFile", deliverable.file());
        s.put("editableFile", deliverable.file());
        s.put("requiredHeadings", DeliverableService.kindOf(deliverable).headings());
        s.put("deliverable", deliverable);
        s.put("d4Minutes", d4Minutes(form.minutes()));
        putAiLimits(s, form.minutes());
        s.put("competencies", form.competencies() == null ? List.of() : form.competencies());
        return toJson(s);
    }

    /** 과제 콘솔이 보여 줄 확인 결과(report.json 내용). 없으면 404 */
    @Transactional(readOnly = true)
    public String report(String code) {
        Task t = records.findByCode(code).orElseThrow(() -> new TaskNotFoundException(code));
        Optional<TaskFile> f = files.findByTaskIdAndPath(t.getId(), REPORT_PATH);
        return f.map(TaskFile::getContent).orElseThrow(() -> new TaskGenReportNotFoundException(code));
    }

    /** 저장 시도 최대 횟수. 동시에 같은 code 로 저장하면 유니크 제약이 걸려 다음 번호로 다시 시도한다 */
    static final int MAX_CODE_ATTEMPTS = 5;

    /**
     * code 중복(tasks.code 유니크 위반)으로 실패하면 다음 번호로 처음부터 다시 저장한다.
     * 시도마다 새 트랜잭션이라, 실패한 시도의 tasks/task_files 는 롤백으로 남지 않고 과제 id 도 다시 받는다.
     * 이 메서드는 트랜잭션 밖에서 불려야 한다(바깥 트랜잭션이 있으면 롤백 뒤 이어 쓸 수 없다).
     */
    /**
     * 생성 작업에서 부른 저장이면 저장 트랜잭션 안에서 작업에 과제 code 를 묶는다. 이미 다른 저장이 묶였거나 내 작업이 아니면 저장 전체를 롤백한다
     * (저장과 작업 기록이 따로 커밋돼 서버가 그 사이에 죽으면 재시도가 같은 과제를 또 저장하던 문제)
     */
    private static void claimJob(String code) {
        JobCallService job = JobCallService.current();
        if (job != null && !job.claimTask(code)) {
            throw new com.pair.domain.taskgen.exception.JobLostException("작업이 다른 워커에게 넘어갔거나 이미 과제가 저장되어 저장하지 않습니다: " + job.jobId());
        }
    }

    private String withCodeRetry(IntFunction<String> attemptSave) {
        DataIntegrityViolationException last = null;
        for (int attempt = 0; attempt < MAX_CODE_ATTEMPTS; attempt++) {
            try {
                return attemptSave.apply(attempt);
            } catch (DataIntegrityViolationException e) {
                if (!isCodeConflict(e)) throw e;
                last = e;
            }
        }
        throw last;
    }

    /**
     * code 겹침인지(유니크 위반 SQLState 23505, H2 도 같음). 다른 무결성 오류(길이 초과 등)와 task_files 경로 중복(task_files_task_id_path_key)은
     * 다시 저장해도 같은 오류라 재시도하지 않는다(과제 id 만 낭비한다)
     */
    static boolean isCodeConflict(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && "23505".equals(sql.getSQLState())) return !String.valueOf(sql.getMessage()).toLowerCase().contains("task_files");
            if (t.getClass().getSimpleName().contains("ConstraintViolation") && String.valueOf(t.getMessage()).toLowerCase().contains("code")) return true;
        }
        return false;
    }

    private String uniqueCode(String wanted, String title, String fallback, int attempt) {
        String base = slug(wanted);
        if (base.isEmpty()) base = slug(title);
        if (base.isEmpty()) base = fallback;
        // 첫 시도는 base, 다시 시도할 때는 이미 충돌한 번호를 건너뛴다 (조회에 안 보여도 -2, -3 … 로 올라간다)
        int n = attempt == 0 ? 1 : attempt + 1;
        String code = n == 1 ? base : base + "-" + n;
        while (records.findByCode(code).isPresent()) code = base + "-" + (++n);
        return code;
    }

    /** 영문 소문자·숫자·하이픈만 남긴다 */
    public static String slug(String s) {
        if (s == null) return "";
        String v = s.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(?:^-+)|(?:-+$)", "");
        return v.length() > 40 ? v.substring(0, 40).replaceAll("-+$", "") : v;
    }

    /** ticket: 출력 비교형 과제의 업무 티켓(TicketDto 또는 기준 과제 settings 에서 읽은 JSON). 없으면 칸을 만들지 않는다 */
    private String settings(DevDraftDto d, TaskGenRequest form, String open, Object ticket) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("openFile", open);
        if (ticket != null) s.put("ticket", ticket);
        s.put("editableFile", null);
        s.put("requiredHeadings", List.of());
        s.put("d4Minutes", d4Minutes(form.minutes()));
        putAiLimits(s, form.minutes());
        s.put("competencies", form.competencies() == null ? List.of() : form.competencies());
        return toJson(s);
    }

    /**
     * 처음 열어 둘 파일(DEV). 결함이 있는 파일을 열어 두면 어디를 볼지 알려 주는 셈이라 결함 위치(hiddenFlaws)에 이름이 있는
     * 파일은 피한다. 설명·요구사항이 이름을 대는 src 파일(호출하는 쪽)을 먼저, 없으면 결함과 상관없는 첫 src 파일, 그것도 없으면 첫 src 파일
     */
    static String openFile(DevDraftDto d) {
        List<String> src = d.files().stream().map(DevDraftDto.FileDraft::path)
                .filter(p -> p.startsWith("src/") && SourceLanguage.isAnySource(p) && !(d.outputTask() && OutputCases.isFixed(p))).toList();
        String flaws = d.hiddenFlaws() == null ? "" : d.hiddenFlaws().stream().map(f -> f.description() + " " + f.verifyWith()).reduce("", String::concat);
        String text = String.join("\n", d.description() == null ? List.of() : d.description()) + "\n" + String.join("\n", d.requirements() == null ? List.of() : d.requirements());
        java.util.Optional<String> test = d.files().stream().map(DevDraftDto.FileDraft::path).filter(p -> p.startsWith("test/") && SourceLanguage.isAnySource(p) && !named(flaws, p)).findFirst();
        if (test.isPresent()) return test.get();
        List<String> clean = src.stream().filter(p -> !named(flaws, p)).toList();
        return clean.stream().filter(p -> named(text, p)).findFirst().orElse(clean.stream().findFirst().orElse(src.stream().findFirst().orElse(null)));
    }

    /**
     * 언어판이 처음 여는 파일: 기준(Java) 과제가 여는 파일과 같은 클래스의 파일(C++ 은 .h, Python 은 .py).
     * 파일 순서나 날짜 헤더(date.h) 때문에 다른 파일이 열리지 않게 코드가 정한다. 짝을 못 찾으면 기준 과제와 같은 규칙(openFile)
     */
    static String variantOpenFile(String baseOpen, DevDraftDto variant) {
        if (baseOpen != null) {
            String key = TranslationService.fileKey(baseOpen);
            List<String> same = variant.files().stream().map(DevDraftDto.FileDraft::path)
                    .filter(p -> p.startsWith("src/") && SourceLanguage.isAnySource(p) && TranslationService.fileKey(p).equals(key)).toList();
            java.util.Optional<String> pick = same.stream().filter(p -> p.endsWith(".h")).findFirst().or(() -> same.stream().findFirst());
            if (pick.isPresent()) return pick.get();
        }
        return openFile(variant);
    }

    /** 글에 파일 경로나 클래스 이름(파일 이름에서 .java 뺀 것)이 단어로 있는가 */
    private static boolean named(String text, String path) {
        String base = path.substring(path.lastIndexOf('/') + 1);
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        return text.contains(path) || java.util.regex.Pattern.compile("(?<![A-Za-z0-9_])" + java.util.regex.Pattern.quote(stem) + "(?![A-Za-z0-9_])").matcher(text).find();
    }

    /** E6: 과제별 AI 제한(턴·한 번에 첨부·첨부 맥락)을 제한시간 기본값으로 settings 에 함께 저장한다 */
    private static void putAiLimits(Map<String, Object> s, int minutes) {
        AiLimitsDto l = AiLimitsDto.forMinutes(minutes);
        s.put("aiTurns", l.turns());
        s.put("aiMaxAttach", l.maxAttach());
        s.put("aiContextChars", l.contextChars());
    }

    /**
     * tasks.task_id 는 PostgreSQL 에서는 시퀀스, 테스트 DB(H2)에서는 최댓값+1 로 정한다.
     * H2 는 아직 커밋 안 된 저장의 id 가 최댓값에 안 보여 동시에 저장하면 같은 id 를 골라, 뒤 저장이 앞 저장의 행 잠금을 기다리다
     * 시간 초과로 실패했다. 이 프로세스에서 이미 나눠 준 id 보다 큰 값을 준다
     */
    public long nextTaskId() {
        if (postgres()) {
            Long id = jdbc.queryForObject("select nextval(pg_get_serial_sequence('tasks', 'task_id'))", Long.class);
            return id == null ? 1 : id;
        }
        Long max = jdbc.queryForObject("select coalesce(max(task_id), 0) + 1 from tasks", Long.class);
        long db = max == null ? 1 : max;
        return issuedH2Id.updateAndGet(prev -> Math.max(prev + 1, db));
    }

    private final java.util.concurrent.atomic.AtomicLong issuedH2Id = new java.util.concurrent.atomic.AtomicLong();
    private volatile Boolean postgres;

    private boolean postgres() {
        if (postgres == null) postgres = "PostgreSQL".equals(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getDatabaseProductName()));
        return postgres;
    }

    private static TaskFile file(long taskId, String path, String content, String visibility, boolean readOnly) {
        return new TaskFile(taskId, path, content, mime(path), content.getBytes(StandardCharsets.UTF_8).length, visibility, readOnly);
    }

    private static String mime(String path) {
        if (path.endsWith(".java")) return "text/x-java-source";
        if (path.endsWith(".py")) return "text/x-python";
        if (path.endsWith(".cpp") || path.endsWith(".h") || path.endsWith(".hpp")) return "text/x-c++src";
        if (path.endsWith(".md")) return "text/markdown";
        if (path.endsWith(".csv")) return "text/csv";
        if (path.endsWith(".json")) return "application/json";
        return "text/plain";
    }

    private String toJson(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 으로 바꾸지 못했습니다.", e);
        }
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String orElse(String s, String other) {
        return s == null || s.isBlank() ? other : s.strip();
    }
}
