package com.pair.domain.scoring.service;

import org.junit.jupiter.api.Tag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.pair.infra.ai.EmbeddingClient;
import com.pair.infra.ai.Judge;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.task.entity.DocumentPage;
import com.pair.domain.task.repository.DocumentPageRepository;
import com.pair.domain.task.service.TaskCatalogService;
import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.entity.TaskQuestion;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.domain.task.TestTasks;

/** 비개발 채점의 제공 자료: 과제 원본(PDF 포함)에서 가져오고, auto 로 full(캐시 앞부분)/rag(뒷부분)를 고른다. AI·임베딩은 가짜. */
@SpringBootTest
@ActiveProfiles("examtest")
@Tag("slow")
class ScoringReferenceTest {

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("pair.data-dir", () -> dataDir.toString());
    }

    /** "가격"이 들어간 글은 (1,0), 아니면 (0,1) */
    @MockitoBean EmbeddingClient embeddings;

    @Autowired ScoringService scoring;
    @Autowired ReferenceDocService referenceDocs;
    @Autowired TaskDefRepository tasks;
    @Autowired TaskCatalogService catalog;
    @Autowired AttemptStateRepository store;
    @Autowired TaskRepository taskRecords;
    @Autowired TaskFileRepository taskFiles;
    @Autowired TaskQuestionRepository taskQuestions;
    @Autowired DocumentPageRepository pages;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;

    /** pair_scoring_vendor_missing_total{vendor}. 컨텍스트를 다른 테스트와 같이 쓰므로 실행 전후 차이로 본다 */
    private double missing(String vendor) {
        var c = meters.find("pair_scoring_vendor_missing_total").tag("vendor", vendor).counter();
        return c == null ? 0 : c.count();
    }
    @Autowired com.pair.domain.task.repository.QuestionSourceRepository sourceRecords;
    @Autowired com.pair.domain.attempt.service.AttemptRegistryService registry;

    static final String BIG = "big-biz";
    final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    // 채점은 버전의 공통 규칙을 그대로 쓴다: 운영 기본 버전(v3_가산식)과 같은 가산식 규칙을 넣는다
    final PromptVersionStateDto version = new PromptVersionStateDto("20261120-1100_ref-test", "ref", null, now, null,
            ScoringPromptService.ADDITIVE_JUDGE_SYSTEM, Map.of());

    @BeforeEach
    void setUp() {
        pages.deleteAll();
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        long small = 2L;
        TaskFile pdf = pdf(small, "자료/설문보고서.pdf");
        pages.save(new DocumentPage(pdf.getId(), 2, "둘째 쪽 글: 가격 인상 여파"));
        pages.save(new DocumentPage(pdf.getId(), 1, "첫 쪽 글: 이탈 사유"));
        taskFiles.save(new TaskFile(small, "자료/숨김.md", "숨은 자료 글", "text/markdown", 10, TaskFile.HIDDEN, true));
        taskFiles.save(new TaskFile(small, "참고/밖의파일.md", "자료 밖 글", "text/markdown", 10, TaskFile.VISIBLE, false));
        // 큰 자료 과제: PDF 6쪽 × 2500자 = 15000자 (> 12000)
        Task big = new Task(60L, BIG, "큰 자료 과제", "BIZ", 60, Task.Usage.SELF, Task.Status.OPEN, null, 1L, now);
        big.setContent("설명", "요구", "{\"openFile\":\"기획안.md\",\"editableFile\":null,\"requiredHeadings\":[],\"d4Minutes\":[10,20,30,40]}");
        taskRecords.save(big);
        taskFiles.deleteAll(taskFiles.findAll().stream().filter(f -> f.getTaskId() == 60L).toList());
        taskFiles.save(new TaskFile(60L, "기획안.md", "", "text/markdown", 0, TaskFile.VISIBLE, false));
        taskFiles.save(new TaskFile(60L, "checklist.md", "체크", "text/markdown", 10, TaskFile.HIDDEN, true));
        TaskFile bigPdf = pdf(60L, "자료/큰보고서.pdf");
        for (int i = 1; i <= 6; i++) {
            String filler = ("쪽" + i + " 내용 ").repeat(2500 / 6);
            pages.save(new DocumentPage(bigPdf.getId(), i, (i == 6 ? "가격 " : "") + filler));
        }
        taskQuestions.deleteAll(taskQuestions.findAll().stream().filter(q -> q.getTaskId() == 60L).toList());
        sourceRecords.deleteAll();
        taskFiles.save(new TaskFile(60L, "_gen/report.json",
                "{\"details\":{\"trap\":{\"description\":\"6쪽의 단서를 놓치면 가격 인상이 이득처럼 보인다\",\"evidence\":\"\\\"쪽6 내용 쪽6 내용\\\"\"}}}",
                "application/json", 100, TaskFile.HIDDEN, true));
        var q1 = taskQuestions.save(new TaskQuestion(60L, "TASK", "SHORT", 1, "문항 하나"));
        var q2 = taskQuestions.save(new TaskQuestion(60L, "TASK", "SINGLE", 2, "문항 둘"));
        sourceRecords.save(new com.pair.domain.task.entity.QuestionSource(q1.getId(), bigPdf.getId(), "5,6"));
        sourceRecords.save(new com.pair.domain.task.entity.QuestionSource(q2.getId(), bigPdf.getId(), null));
        when(embeddings.modelName()).thenReturn("text-embedding-3-small");
        when(embeddings.embed(anyList())).thenAnswer(inv -> {
            List<String> texts = inv.getArgument(0);
            List<float[]> v = new ArrayList<>();
            for (String t : texts) v.add(t.contains("가격") ? new float[]{1, 0} : new float[]{0, 1});
            return new EmbeddingClient.Result(v, texts.size());
        });
    }

    /**
     * 큰 자료 과제(60번)는 자가진단·공개 과제라 남겨 두면, 같은 JVM 에서 이어서 도는 과제 목록 테스트(TaskListApiTest)가
     * "과제 2개"를 기대하다 실패한다. 테스트 DB 는 JVM 안에서 모든 컨텍스트가 같이 쓴다.
     */
    @AfterEach
    void removeBigTask() {
        sourceRecords.deleteAll();
        pages.deleteAll();
        taskQuestions.deleteAll(taskQuestions.findAll().stream().filter(q -> q.getTaskId() == 60L).toList());
        taskFiles.deleteAll(taskFiles.findAll().stream().filter(f -> f.getTaskId() == 60L).toList());
        taskRecords.deleteById(60L);
    }

    private TaskFile pdf(long taskId, String path) {
        TaskFile f = new TaskFile(taskId, path, null, "application/pdf", 1000, TaskFile.VISIBLE, true);
        f.setStorageKey("tasks/" + taskId + "/" + path);
        return taskFiles.save(f);
    }

    @Test
    void 자료는_텍스트와_PDF_쪽_글을_경로_순으로_돌려준다() {
        Map<String, String> m = tasks.materials(TestTasks.SELF_BIZ);
        assertThat(m.keySet()).containsExactly("자료/설문보고서.pdf", "자료/요금제별_매출.csv", "자료/이탈_설문_요약.md");
        assertThat(m.get("자료/설문보고서.pdf")).isEqualTo("--- 1쪽 ---\n첫 쪽 글: 이탈 사유\n--- 2쪽 ---\n둘째 쪽 글: 가격 인상 여파\n");
        assertThat(m.get("자료/요금제별_매출.csv")).isEqualTo(tasks.visibleFiles(TestTasks.SELF_BIZ).get("자료/요금제별_매출.csv"));
        assertThat(String.join("", m.values())).doesNotContain("숨은 자료 글").doesNotContain("자료 밖 글");
    }

    @Test
    void 실전_복사본은_원본_자료를_쓴다() {
        String code = catalog.definitionCode(catalog.require(TestTasks.LIVE_BIZ));
        assertThat(code).isEqualTo(TestTasks.SELF_BIZ);
        assertThat(tasks.materials(code)).isEqualTo(tasks.materials(TestTasks.SELF_BIZ)).containsKey("자료/설문보고서.pdf");
    }

    @Test
    void auto_기준과_강제_선택() {
        Map<String, String> m = Map.of("자료/a.md", "x".repeat(100));
        assertThat(ReferenceDocService.useRag(m, "auto", 100)).isFalse();
        assertThat(ReferenceDocService.useRag(m, "auto", 99)).isTrue();
        assertThat(ReferenceDocService.useRag(m, "full", 1)).isFalse();
        assertThat(ReferenceDocService.useRag(m, "rag", 1_000_000)).isTrue();
        assertThat(ReferenceDocService.useRag(Map.of(), "rag", 1)).isFalse();
    }

    record Prompt(String system, String prefix, String body) {}

    private String newAttempt(String taskCode, long taskId, Map<String, String> files) {
        var r = registry.save(com.pair.domain.attempt.entity.Attempt.self(1L, taskId, "gpt-test", now));
        String id = String.valueOf(r.getId());
        store.create(new AttemptStateDto(id, taskCode, "openai", "gpt-test", now, null, null, null,
                AttemptStateDto.Status.SCORING, List.of(), null, null), files);
        store.save(store.load(id).withSubmitted(now.plusSeconds(1)));
        return id;
    }

    private Map<String, Object> run(String attemptId, List<Prompt> seen) {
        ScoringService.Calls fake = (Judge base, int repeat, String system, String prefix, String body) -> {
            synchronized (seen) {
                seen.add(new Prompt(system, prefix, body));
            }
            return new Judge.Result<>(new ScoringService.JudgeResult(List.of()), 0, 0, 0);
        };
        return scoring.evaluate(store, attemptId, new ScoringService.Options(version, 1), fake);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> ref(Map<String, Object> report) {
        return (Map<String, Object>) report.get("referenceDocs");
    }

    @Test
    void 자료가_작으면_full_이고_같은_과제_두_응시의_prefix가_글자까지_같다() {
        String a1 = newAttempt(TestTasks.SELF_BIZ, 2L, Map.of("기획안.md", "# 기획안\n가격은 5,900원이다."));
        String a2 = newAttempt(TestTasks.SELF_BIZ, 2L, Map.of("기획안.md", "# 전혀 다른 기획안\n이탈률은 7.9%다."));
        List<Prompt> p1 = Collections.synchronizedList(new ArrayList<>());
        List<Prompt> p2 = Collections.synchronizedList(new ArrayList<>());
        Map<String, Object> r1 = run(a1, p1);
        run(a2, p2);

        assertThat(ref(r1)).containsEntry("mode", "full").containsEntry("inCachedPrefix", true).containsEntry("setting", "auto");
        assertThat(p1).isNotEmpty();
        // 같은 응시의 모든 호출, 그리고 다른 응시의 prefix 까지 똑같다 (프롬프트 캐시가 맞는 조건)
        // (일반 판정 하나와 후속 답변만 보는 F1, F3 판정 하나, 후자는 제공 자료가 없다)
        assertThat(p1.stream().map(Prompt::prefix).distinct()).hasSize(2);
        Prompt main1 = p1.stream().filter(p -> p.prefix().contains("# 제공 자료")).findFirst().orElseThrow();
        Prompt main2 = p2.stream().filter(p -> p.prefix().contains("# 제공 자료")).findFirst().orElseThrow();
        assertThat(p1.stream().map(Prompt::prefix).filter(p -> p.contains("# 제공 자료")).distinct()).hasSize(1);
        assertThat(main1.prefix()).isEqualTo(main2.prefix());
        assertThat(main1.prefix()).contains("# 제공 자료").contains("--- 1쪽 ---\n첫 쪽 글: 이탈 사유").contains("월,");
        assertThat(main1.prefix().indexOf("설문보고서.pdf")).isLessThan(main1.prefix().indexOf("요금제별_매출.csv"));
        assertThat(main1.body()).doesNotContain("# 제공 자료").doesNotContain("첫 쪽 글");
        assertThat(main1.prefix()).doesNotContain("숨은 자료 글").doesNotContain("자료 밖 글");
    }

    @Test
    void 응시자가_자료_파일을_고쳐도_채점에는_원본_자료가_들어간다() {
        String original = tasks.visibleFiles(TestTasks.SELF_BIZ).get("자료/요금제별_매출.csv");
        Map<String, String> files = new LinkedHashMap<>();
        files.put("기획안.md", "# 기획안\n내용");
        files.put("자료/요금제별_매출.csv", "월,가입자\n10월,TAMPERED");
        List<Prompt> seen = Collections.synchronizedList(new ArrayList<>());
        run(newAttempt(TestTasks.SELF_BIZ, 2L, files), seen);

        String all = seen.getFirst().prefix() + seen.getFirst().body();
        assertThat(all).contains(original).doesNotContain("TAMPERED");
    }

    @Test
    void 자료가_기준을_넘으면_rag_이고_조각은_body에_들어간다() {
        String id = newAttempt(BIG, 60L, Map.of("기획안.md", "# 기획안\n가격은 5,900원이다."));
        List<Prompt> seen = Collections.synchronizedList(new ArrayList<>());
        Map<String, Object> report = run(id, seen);

        assertThat(ref(report)).containsEntry("mode", "rag").containsEntry("inCachedPrefix", false).containsKey("chunkSource");
        assertThat(ref(report).get("chunkSource")).isIn("filled", "db");
        assertThat((Integer) ref(report).get("chars")).isLessThan(15000);
        assertThat(seen.getFirst().prefix()).doesNotContain("# 제공 자료");
        assertThat(seen.getFirst().body()).contains("# 제공 자료").contains("가격");
    }

    @Test
    void 임베딩이_실패하면_채점은_계속되고_자료_전체가_prefix에_들어간다() {
        when(embeddings.embed(anyList())).thenThrow(new IllegalStateException("embedding down"));
        String id = newAttempt(BIG, 60L, Map.of("기획안.md", "# 기획안\n가격은 5,900원이다."));
        List<Prompt> seen = Collections.synchronizedList(new ArrayList<>());
        Map<String, Object> report = run(id, seen);

        assertThat(ref(report)).containsEntry("mode", "full").containsEntry("chunkSource", "fallback").containsEntry("inCachedPrefix", true);
        assertThat(seen.getFirst().prefix()).contains("# 제공 자료").contains("가격");
        assertThat(seen.getFirst().body()).doesNotContain("# 제공 자료");
    }

    @Test
    void 함정이_있는_과제의_prefix에는_근거_문장과_위치가_들어가고_두_응시가_같다() {
        List<Prompt> p1 = Collections.synchronizedList(new ArrayList<>());
        List<Prompt> p2 = Collections.synchronizedList(new ArrayList<>());
        run(newAttempt(BIG, 60L, Map.of("기획안.md", "# 기획안\n가격은 5,900원이다.")), p1);
        run(newAttempt(BIG, 60L, Map.of("기획안.md", "# 다른 기획안\n매출은 100만원이다.")), p2);

        String prefix = p1.getFirst().prefix();
        assertThat(prefix).contains("## 함정과 근거 (응시자는 보지 못함)")
                .contains("- 함정: 6쪽의 단서를 놓치면 가격 인상이 이득처럼 보인다")
                .contains("- 근거 문장: \"쪽6 내용 쪽6 내용\"")
                .contains("- 근거 위치: 자료/큰보고서.pdf 6쪽")
                .contains("- 문항 1: 자료/큰보고서.pdf 5,6쪽")
                .contains("- 문항 2: 자료/큰보고서.pdf");
        assertThat(prefix.indexOf("## 숨은 체크리스트")).isLessThan(prefix.indexOf("## 함정과 근거"));
        assertThat(prefix).doesNotContain("# 판정할 체크 항목"); // 체크 목록은 응시마다 달라 캐시 앞부분 밖(body)에 있다
        assertThat(p1.getFirst().body()).startsWith("\n# 판정할 체크 항목");
        assertThat(p2.getFirst().prefix()).isEqualTo(prefix);
        assertThat(p1.getFirst().body()).doesNotContain("## 함정과 근거");
    }

    @Test
    void 함정_정보가_없는_과제에는_절이_없다() {
        List<Prompt> seen = Collections.synchronizedList(new ArrayList<>());
        run(newAttempt(TestTasks.SELF_BIZ, 2L, Map.of("기획안.md", "# 기획안")), seen);
        assertThat(seen.getFirst().prefix()).doesNotContain("함정과 근거");
        assertThat(tasks.trapNotes(TestTasks.SELF_BIZ)).isNull();
    }

    /** 응시자 질문 하나와 AI 답 하나를 대화로 넣는다. 질문에 붙인 첨부는 AI 턴의 요청 원문에만 남는다 */
    private void addChat(String attemptId, String sentToAi) {
        store.appendTurn(attemptId, new com.pair.domain.attempt.dto.ChatTurnStateDto(1, "user", now.plusSeconds(10), "표를 보고 요약해 줘", null, null, null, null, null, null));
        var request = new com.pair.domain.attempt.dto.ChatTurnStateDto.AssistantRequest("gpt-test", 1000, null, "sys",
                List.of(new com.pair.domain.attempt.dto.ChatTurnStateDto.Message("user", sentToAi)));
        store.appendTurn(attemptId, new com.pair.domain.attempt.dto.ChatTurnStateDto(2, "ai", now.plusSeconds(20), "요약입니다", "openai", "gpt-test", request, 10L, 10L, 100L));
    }

    @Test
    void 가산식은_과정_점수에_g를_곱하고_결과_항목과_큰_감점을_따로_센다() {
        String id = newAttempt(BIG, 60L, Map.of("기획안.md", "# 기획안\n가격은 5,900원이다."));
        addChat(id, "표를 보고 요약해 줘\n<attachment name=\"자료/큰보고서.pdf\" pages=\"6\">\n글\n</attachment>");
        // 비개발 F1, F3 는 후속 질문 답만 보고 판정하므로 후속 질문이 있어야 근거를 댈 수 있다
        taskQuestions.save(new TaskQuestion(60L, TaskQuestion.FOLLOWUP, "ESSAY", 1, "남은 한계는?"));
        // R=0 이어도 AI에게 3번 이상 보냈으면 빈 답안이 아니라 F1, F3 도 판정한다
        for (int seq = 3; seq <= 6; seq += 2) {
            store.appendTurn(id, new com.pair.domain.attempt.dto.ChatTurnStateDto(seq, "user", now.plusSeconds(10L * seq), "더 좁혀 줘", null, null, null, null, null, null));
            var request = new com.pair.domain.attempt.dto.ChatTurnStateDto.AssistantRequest("gpt-test", 1000, null, "sys",
                    List.of(new com.pair.domain.attempt.dto.ChatTurnStateDto.Message("user", "더 좁혀 줘")));
            store.appendTurn(id, new com.pair.domain.attempt.dto.ChatTurnStateDto(seq + 1, "ai", now.plusSeconds(10L * seq + 5), "좁혔습니다", "openai", "gpt-test", request, 10L, 10L, 100L));
        }
        List<Prompt> seen = Collections.synchronizedList(new ArrayList<>());
        ScoringService.Calls shownEverywhere = (Judge base, int repeat, String system, String prefix, String body) -> {
            synchronized (seen) {
                seen.add(new Prompt(system, prefix, body));
            }
            // 가점 체크는 모두 근거와 함께 보임, 큰 감점(S)은 해당 없음
            // 후속 답변만 보는 호출(비개발 F1, F3)은 대화 턴 근거를 쓸 수 없어 후속 질문을 근거로 댄다
            List<String> evidence = body.contains("후속 Q1.") && !body.contains("# 대화 기록") ? List.of("후속 Q1") : List.of("#T01");
            List<ScoringService.CheckVerdict> verdicts = AdditiveRubricService.BIZ.stream()
                    .filter(c -> c.method() == RubricService.Method.JUDGE)
                    .map(c -> new ScoringService.CheckVerdict(c.code(), !AdditiveRubricService.isPenalty(c.code()), 0, evidence, "이유"))
                    .toList();
            return new Judge.Result<>(new ScoringService.JudgeResult(verdicts), 0, 0, 0);
        };
        Map<String, Object> report = scoring.evaluate(store, id, new ScoringService.Options(version, 1), shownEverywhere);

        assertThat(report).containsEntry("scheme", "additive");
        @SuppressWarnings("unchecked")
        List<ScoringService.ItemResult> items = (List<ScoringService.ItemResult>) report.get("items");
        Map<String, Integer> score = new LinkedHashMap<>();
        items.forEach(i -> score.put(i.key(), i.score()));
        // 문항 2개를 한 문항도 못 맞춰 R 0, g 0.5: 과정 20/15/10/10/15 가 반으로. 결과 0, 시간 제한 감점 4(0 미만이면 0)
        assertThat(score).containsEntry("usage", 10).containsEntry("control", 8).containsEntry("decomposition", 5)
                .containsEntry("delegation", 5).containsEntry("potential", 8).containsEntry("delivery", 0);
        assertThat(report.get("total")).isEqualTo(score.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(36);
        assertThat(report.get("result")).isEqualTo(Map.of("known", true, "ratio", 0.0, "g", 0.5, "points", 0, "max", 30));
        // 점수는 DB 가 다시 계산해도(배점 - 체크별 못 받은 점수 합) 같다
        for (ScoringService.ItemResult it : items) {
            assertThat(Math.max(0, it.max() - it.checks().stream().mapToInt(ScoringService.CheckOutcome::deducted).sum())).as(it.key()).isEqualTo(it.score());
        }
        // 첨부 파일 이름이 판정 입력에 들어가고, 가산식 규칙과 판정 방향 안내가 들어간다
        // 판정 호출은 병렬이라 순서가 정해지지 않는다: 대화 기록을 보는 호출(후속 답변만 보는 F1, F3 호출이 아닌 것)을 고른다
        Prompt chat = seen.stream().filter(p -> p.body().contains("# 대화 기록")).findFirst().orElseThrow();
        assertThat(chat.body()).contains("첨부: 자료/큰보고서.pdf(6쪽)").contains("그 행동이 보이면 true");
        assertThat(chat.system()).contains("가점식");
        assertThat(chat.body()).contains("A2:").contains("S1:").doesNotContain("U1:");
        assertThat(chat.prefix()).doesNotContain("A2:").doesNotContain("S1:");
    }

    @Test
    void 채점_모델이_표기가_다른_근거를_대면_저장_전에_통일하고_후속_질문_번호는_후속_Q로_보여_준다() {
        String id = newAttempt(BIG, 60L, Map.of("기획안.md", "# 기획안\n가격은 5,900원이다."));
        addChat(id, "표를 보고 요약해 줘");
        List<Prompt> seen = Collections.synchronizedList(new ArrayList<>());
        ScoringService.Calls fake = (Judge base, int repeat, String system, String prefix, String body) -> {
            seen.add(new Prompt(system, prefix, body));
            // 근거를 "T1"(표기가 다른 근거)로 대면 저장 전에 "#T01" 로 맞춰진다
            List<ScoringService.CheckVerdict> verdicts = AdditiveRubricService.BIZ.stream()
                    .filter(c -> c.method() == RubricService.Method.JUDGE)
                    .map(c -> new ScoringService.CheckVerdict(c.code(), !AdditiveRubricService.isPenalty(c.code()), 0, List.of("T1"), "이유"))
                    .toList();
            return new Judge.Result<>(new ScoringService.JudgeResult(verdicts), 0, 0, 0);
        };
        Map<String, Object> report = scoring.evaluate(store, id, new ScoringService.Options(version, 1), fake);

        assertThat(report).containsEntry("scheme", "additive");
        assertThat(seen.getFirst().system()).contains("후속 질문 \"후속 Q2\"");
        @SuppressWarnings("unchecked")
        List<ScoringService.ItemResult> items = (List<ScoringService.ItemResult>) report.get("items");
        assertThat(items.stream().flatMap(i -> i.checks().stream()).flatMap(c -> c.evidence().stream())).contains("#T01").doesNotContain("T1");
    }

    /** 이 회사(name)의 호출은 모두 예외를 던지고, 나머지 회사는 모든 판정 체크를 근거와 함께 보임으로 답한다. failing 이 null 이면 아무도 실패하지 않는다 */
    private Map<String, Object> runWithFailing(String failing, List<String> failedModels) {
        String id = newAttempt(BIG, 60L, Map.of("기획안.md", "# 기획안\n가격은 5,900원이다."));
        addChat(id, "표를 보고 요약해 줘");
        ScoringService.Calls calls = (Judge base, int repeat, String system, String prefix, String body) -> {
            if (base.name().equals(failing) || "all".equals(failing)) {
                failedModels.add(base.model());
                throw new IllegalStateException("credit exhausted " + base.name());
            }
            List<ScoringService.CheckVerdict> verdicts = AdditiveRubricService.BIZ.stream()
                    .filter(c -> c.method() == RubricService.Method.JUDGE)
                    .map(c -> new ScoringService.CheckVerdict(c.code(), !AdditiveRubricService.isPenalty(c.code()), 0, List.of("#T01"), "이유"))
                    .toList();
            return new Judge.Result<>(new ScoringService.JudgeResult(verdicts), 0, 0, 0);
        };
        return scoring.evaluate(store, id, new ScoringService.Options(version, 1), calls);
    }

    @SuppressWarnings("unchecked")
    private static List<String> notesOf(Map<String, Object> report) {
        return (List<String>) report.get("notes");
    }

    @SuppressWarnings("unchecked")
    private static int totalOf(Map<String, Object> report) {
        List<ScoringService.ItemResult> items = (List<ScoringService.ItemResult>) report.get("items");
        return items.stream().mapToInt(ScoringService.ItemResult::score).sum();
    }

    @Test
    void OpenAI_호출이_모두_실패하면_Claude_표만으로_판정하고_빠진_모델을_notes에_남긴다() {
        List<String> failed = Collections.synchronizedList(new ArrayList<>());
        double openai = missing("openai"), claude = missing("claude"), all = missing("all");
        Map<String, Object> report = runWithFailing("openai", failed);

        assertThat(missing("openai")).isEqualTo(openai + 1);
        assertThat(missing("claude")).isEqualTo(claude);
        assertThat(missing("all")).isEqualTo(all);
        assertThat(failed).isNotEmpty();
        assertThat(report).containsEntry("scheme", "additive");
        assertThat(totalOf(report)).isPositive();
        assertThat(notesOf(report)).anySatisfy(n -> assertThat(n)
                .contains("채점 모델 한쪽이 실패해 남은 모델로만 판정함")
                .contains(failed.getFirst() + ": ")
                .contains("credit exhausted openai"));
    }

    @Test
    void Claude_호출이_모두_실패해도_OpenAI_표만으로_판정하고_notes에_남긴다() {
        List<String> failed = Collections.synchronizedList(new ArrayList<>());
        double claude = missing("claude"), openai = missing("openai");
        Map<String, Object> report = runWithFailing("claude", failed);

        assertThat(missing("claude")).isEqualTo(claude + 1);
        assertThat(missing("openai")).isEqualTo(openai);
        assertThat(failed).isNotEmpty();
        assertThat(totalOf(report)).isPositive();
        assertThat(notesOf(report)).anySatisfy(n -> assertThat(n)
                .contains("채점 모델 한쪽이 실패해 남은 모델로만 판정함")
                .contains(failed.getFirst() + ": ")
                .contains("credit exhausted claude"));
    }

    @Test
    void 아무도_실패하지_않으면_한쪽_실패_notes가_없다() {
        double before = missing("claude") + missing("openai") + missing("all");
        Map<String, Object> report = runWithFailing(null, new ArrayList<>());
        assertThat(notesOf(report)).noneMatch(n -> n.contains("채점 모델 한쪽이 실패해"));
        assertThat(missing("claude") + missing("openai") + missing("all")).isEqualTo(before);
    }

    @Test
    void 모든_채점_표가_실패하면_AiUnavailableException을_던진다() {
        double all = missing("all"), openai = missing("openai");
        assertThatThrownBy(() -> runWithFailing("all", Collections.synchronizedList(new ArrayList<>())))
                .isInstanceOf(com.pair.infra.ai.AiUnavailableException.class)
                .hasMessageContaining("채점 모델 두 개가 모두 실패했습니다")
                .hasMessageContaining("credit exhausted");
        assertThat(missing("all")).isEqualTo(all + 1);
        assertThat(missing("openai")).isEqualTo(openai);
    }

    @Test
    void 가산식에서_AI를_안_쓰면_과정_점수가_없고_설명만_판정한다() {
        String id = newAttempt(BIG, 60L, Map.of("기획안.md", "# 기획안\n가격은 5,900원이다."));
        List<Prompt> seen = Collections.synchronizedList(new ArrayList<>());
        ScoringService.Calls fake = (Judge base, int repeat, String system, String prefix, String body) -> {
            seen.add(new Prompt(system, prefix, body));
            return new Judge.Result<>(new ScoringService.JudgeResult(List.of(new ScoringService.CheckVerdict("F1", true, 0, List.of("Q1"), "이유"))), 0, 0, 0);
        };
        Map<String, Object> report = scoring.evaluate(store, id, new ScoringService.Options(version, 1), fake);

        @SuppressWarnings("unchecked")
        List<ScoringService.ItemResult> items = (List<ScoringService.ItemResult>) report.get("items");
        Map<String, Integer> score = new LinkedHashMap<>();
        items.forEach(i -> score.put(i.key(), i.score()));
        assertThat(score).containsEntry("usage", 0).containsEntry("control", 0).containsEntry("decomposition", 0).containsEntry("delegation", 0);
        // AI를 안 쓰고 결과도 0인 빈 답안이라 F1, F3 도 판정하지 않고 0점
        assertThat(score.get("potential")).isZero();
        assertThat(seen).allSatisfy(p -> assertThat(p.prefix()).doesNotContain("F1:").doesNotContain("A1:").doesNotContain("S1:"));
    }

    @Test
    void 글자_수_비교를_출력한다() {
        StringBuilder out = new StringBuilder("\n[자료 글자 수 비교: 자료 부분 / 프롬프트 전체(근사)]\n");
        for (var c : List.of(List.of(TestTasks.SELF_BIZ, "2", "가격은 5,900원이다."), List.of(BIG, "60", "가격은 5,900원이다."))) {
            String code = c.get(0);
            Map<String, String> m = tasks.materials(code);
            String sub = "# 기획안\n" + c.get(2);
            int full = referenceDocs.build(tasks.materialFiles(code), sub, false).chars();
            int rag = referenceDocs.build(tasks.materialFiles(code), sub, true).chars();
            boolean autoRag = ReferenceDocService.useRag(m, "auto", 12000);
            List<Prompt> seen = Collections.synchronizedList(new ArrayList<>());
            run(newAttempt(code, Long.parseLong(c.get(1)), Map.of("기획안.md", sub)), seen);
            Prompt p = seen.getFirst();
            int base = p.system().length() + p.prefix().length() + p.body().length() - (autoRag ? rag : full);
            out.append(String.format("%s | 자료 원문 %d자 | full 자료 %d / 전체 %d | rag 자료 %d / 전체 %d | auto=%s%n",
                    code, m.values().stream().mapToInt(String::length).sum(), full, base + full, rag, base + rag, autoRag ? "rag" : "full"));
        }
        String notes = tasks.trapNotes(BIG);
        out.append(String.format("함정·근거 절(big-biz): %d자%n", notes == null ? 0 : notes.length()));
        System.out.println(out);
    }
}
