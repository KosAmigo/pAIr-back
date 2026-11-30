package com.pair.domain.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.TreeMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.exception.AgentToolException;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.repository.DbAttemptStateRepository;
import com.pair.domain.task.entity.DocumentPage;
import com.pair.domain.task.entity.QuestionChoice;
import com.pair.domain.task.entity.ShortAnswerKey;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.entity.TaskQuestion;
import com.pair.domain.task.repository.DocumentPageRepository;
import com.pair.domain.task.repository.QuestionChoiceRepository;
import com.pair.domain.task.repository.ShortAnswerKeyRepository;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;

/** 읽기 전용 도구 묶음 3개(응시·과제·계산)가 고정 데이터에서 맞는 값을 돌려주는지, 틀린 입력은 오류 메시지로 알리는지 확인한다(스프링 없음) */
class AgentToolServiceTest {

    static final ObjectMapper JSON = new ObjectMapper();

    static JsonNode args(String json) {
        try {
            return JSON.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String call(AgentToolService svc, String tool, String argsJson) {
        AgentToolDto t = svc.tools().stream().filter(x -> x.name().equals(tool)).findFirst().orElseThrow();
        return t.handler().apply(args(argsJson));
    }

    // ── 응시 ─────────────────────────────

    DbAttemptStateRepository attempts;
    TaskDefRepository defs;
    AttemptToolService attemptTools;

    static JsonNode event(String type, String at, String extra) {
        return args("{\"type\":\"" + type + "\",\"at\":\"" + at + "\"" + (extra.isEmpty() ? "" : "," + extra) + "}");
    }

    @BeforeEach
    void setUp() {
        attempts = mock(DbAttemptStateRepository.class);
        defs = mock(TaskDefRepository.class);
        attemptTools = new AttemptToolService(attempts, defs, JSON, null);
        Instant t = Instant.parse("2026-11-30T09:00:00Z");
        when(attempts.load("7")).thenReturn(new AttemptStateDto("7", "order-deadlock", "openai", "gpt", t, null, null, null, AttemptStateDto.Status.DONE, List.of(), null, null));
        when(attempts.turns("7")).thenReturn(List.of(
                new ChatTurnStateDto(1, "user", t, "A.java 의 락 순서가 왜 문제야?", null, null, null, null, null, null),
                new ChatTurnStateDto(2, "ai", t.plusSeconds(5), "락을 반대 순서로 잡아서 교착이 납니다.", "openai", "gpt", null, 10L, 20L, 300L),
                new ChatTurnStateDto(3, "user", t.plusSeconds(60), "고쳐 줘", null, null, null, null, null, null)));
        when(attempts.events("7")).thenReturn(List.of(
                event("start", "2026-11-30T09:00:00Z", "\"taskId\":\"order-deadlock\""),
                event("save", "2026-11-30T09:05:00Z", "\"path\":\"src/A.java\",\"length\":23,\"content\":\"class A {\\n int x;\\n}\\n\""),
                event("run", "2026-11-30T09:06:00Z", "\"passed\":false"),
                event("save", "2026-11-30T09:10:00Z", "\"path\":\"src/A.java\",\"length\":40,\"content\":\"class A {\\n int y;\\n int z;\\n}\\n\""),
                event("run", "2026-11-30T09:11:00Z", "\"passed\":true")));
        when(attempts.readFiles("7")).thenReturn(new TreeMap<>(Map.of("src/A.java", "class A {\n int y;\n int z;\n}\n", "README.md", "# 읽기")));
        when(defs.visibleFiles("order-deadlock")).thenReturn(Map.of("src/A.java", "class A {\n int w;\n}\n"));
        when(attempts.turns("404")).thenThrow(new NoSuchElementException("없는 응시입니다: 404"));
    }

    @Test
    @DisplayName("read_transcript: 턴 번호(#T01)·역할과 함께 대화를 돌려주고, fromTurn·toTurn 으로 범위를 좁힌다")
    void readTranscript() {
        String all = call(attemptTools, "read_transcript", "{\"attemptId\":\"7\"}");
        assertThat(all).contains("#T01 user").contains("락 순서가 왜 문제야?").contains("#T02 ai").contains("#T03 user");

        String range = call(attemptTools, "read_transcript", "{\"attemptId\":\"7\",\"fromTurn\":2,\"toTurn\":2}");
        assertThat(range).contains("#T02 ai").doesNotContain("#T01").doesNotContain("#T03");
        assertThat(call(attemptTools, "read_transcript", "{\"attemptId\":\"7\",\"fromTurn\":9}")).contains("no turns in that range").contains("1..3");
    }

    @Test
    @DisplayName("read_transcript: 긴 턴은 잘라 범위를 좁혀 다시 읽으라고 알린다. 없는 응시는 오류 메시지")
    void transcriptTruncatesAndReportsUnknownAttempt() {
        when(attempts.turns("8")).thenReturn(List.of(new ChatTurnStateDto(1, "user", Instant.now(), "가".repeat(5000), null, null, null, null, null, null)));
        String out = call(attemptTools, "read_transcript", "{\"attemptId\":\"8\"}");
        assertThat(out).contains("truncated 2000 of 5000 chars");

        assertThatThrownBy(() -> call(attemptTools, "read_transcript", "{\"attemptId\":\"404\"}")).isInstanceOf(AgentToolException.class).hasMessage("Attempt not found: 404");
    }

    @Test
    @DisplayName("list_events: 인덱스·시간·종류와 요약(저장한 내용은 글자 수로)을 한 줄씩, types·시간 범위로 거른다")
    void listEvents() {
        String all = call(attemptTools, "list_events", "{\"attemptId\":\"7\"}");
        assertThat(all.split("\n")).hasSize(5);
        assertThat(all).contains("[1] 2026-11-30T09:05:00Z save path=src/A.java content=<20 chars> length=23").doesNotContain("class A {");
        assertThat(all).contains("[4] 2026-11-30T09:11:00Z run passed=true");

        String runs = call(attemptTools, "list_events", "{\"attemptId\":\"7\",\"types\":[\"run\"]}");
        assertThat(runs.split("\n")).hasSize(2).allMatch(l -> l.contains(" run"));

        String window = call(attemptTools, "list_events", "{\"attemptId\":\"7\",\"from\":\"2026-11-30T09:06:00Z\",\"to\":\"2026-11-30T09:10:00Z\"}");
        assertThat(window).contains("[2]").contains("[3]").doesNotContain("[1]").doesNotContain("[4]");

        assertThat(call(attemptTools, "list_events", "{\"attemptId\":\"7\",\"types\":[\"submit\"]}")).contains("no events match").contains("0..4");
        assertThatThrownBy(() -> call(attemptTools, "list_events", "{\"attemptId\":\"7\",\"from\":\"어제\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("ISO-8601");
    }

    @Test
    @DisplayName("read_event: 저장 이벤트의 파일 내용까지 전부 돌려주고, 범위 밖 인덱스는 유효 범위를 알려 준다")
    void readEvent() {
        String e = call(attemptTools, "read_event", "{\"attemptId\":\"7\",\"index\":1}");
        assertThat(e).contains("\"type\" : \"save\"").contains("class A {").contains("int x;");
        assertThatThrownBy(() -> call(attemptTools, "read_event", "{\"attemptId\":\"7\",\"index\":9}")).isInstanceOf(AgentToolException.class).hasMessageContaining("0..4");
    }

    @Test
    @DisplayName("read_final_file: 줄 번호를 붙여 돌려주고 줄 범위를 받는다. 없는 파일이면 있는 파일 목록을 알려 준다")
    void readFinalFile() {
        String all = call(attemptTools, "read_final_file", "{\"attemptId\":\"7\",\"path\":\"src/A.java\"}");
        assertThat(all).startsWith("1| class A {").contains("3|  int z;");
        String part = call(attemptTools, "read_final_file", "{\"attemptId\":\"7\",\"path\":\"src/A.java\",\"fromLine\":2,\"toLine\":3}");
        assertThat(part).startsWith("2|  int y;").doesNotContain("1| class A").contains("(lines 2-3 of 5)");
        assertThatThrownBy(() -> call(attemptTools, "read_final_file", "{\"attemptId\":\"7\",\"path\":\"B.java\"}")).isInstanceOf(AgentToolException.class)
                .hasMessageContaining("src/A.java").hasMessageContaining("README.md");
    }

    @Test
    @DisplayName("diff_files: 기본은 과제 시작 파일 → 최종 파일, 이벤트 인덱스로 두 시점을 고르면 그 시점의 마지막 저장끼리 비교한다")
    void diffFiles() {
        String d = call(attemptTools, "diff_files", "{\"attemptId\":\"7\",\"path\":\"src/A.java\"}");
        assertThat(d).contains("task start file").contains("final file").contains("-2  int w;").contains("+2  int y;").contains("+3  int z;");

        String between = call(attemptTools, "diff_files", "{\"attemptId\":\"7\",\"path\":\"src/A.java\",\"fromEventIndex\":1,\"toEventIndex\":3}");
        assertThat(between).contains("-2  int x;").contains("+2  int y;").contains("+3  int z;").doesNotContain("int w");

        String same = call(attemptTools, "diff_files", "{\"attemptId\":\"7\",\"path\":\"src/A.java\",\"fromEventIndex\":3}");
        assertThat(same).contains("(no differences)");
        // 저장이 없는 시점은 오류
        assertThatThrownBy(() -> call(attemptTools, "diff_files", "{\"attemptId\":\"7\",\"path\":\"src/A.java\",\"fromEventIndex\":0}")).isInstanceOf(AgentToolException.class).hasMessageContaining("No content");
    }

    @Test
    @DisplayName("줄 비교: 바뀐 줄만 옛 줄 번호(-)와 새 줄 번호(+)로 보여 준다")
    void lineDiff() {
        assertThat(AttemptToolService.lineDiff("a\nb\nc", "a\nB\nc\nd")).isEqualTo("-2 b\n+2 B\n+4 d");
        assertThat(AttemptToolService.lineDiff("same", "same")).isEmpty();
    }

    // ── 과제 ─────────────────────────────

    TaskRepository taskRepo;
    TaskFileRepository files;
    DocumentPageRepository pages;
    TaskQuestionRepository questions;
    QuestionChoiceRepository choices;
    ShortAnswerKeyRepository shortKeys;
    TaskToolService taskTools;

    private TaskToolService taskSetup() {
        taskRepo = mock(TaskRepository.class);
        files = mock(TaskFileRepository.class);
        pages = mock(DocumentPageRepository.class);
        questions = mock(TaskQuestionRepository.class);
        choices = mock(QuestionChoiceRepository.class);
        shortKeys = mock(ShortAnswerKeyRepository.class);
        Task task = mock(Task.class);
        when(task.getId()).thenReturn(5L);
        when(task.getParentTaskId()).thenReturn(null);
        when(taskRepo.findByCode("pricing-plan")).thenReturn(Optional.of(task));
        Task copy = mock(Task.class);
        when(copy.getParentTaskId()).thenReturn(5L);
        when(taskRepo.findByCode("pricing-plan-live")).thenReturn(Optional.of(copy));
        TaskFile csv = new TaskFile(5L, "자료/sales.csv", "product,month,amount\nA,2026-10,100\n", "text/csv", 40, TaskFile.VISIBLE, true);
        TaskFile pdf = new TaskFile(5L, "자료/policy.pdf", null, "application/pdf", 9000, TaskFile.VISIBLE, true);
        TaskFile hidden = new TaskFile(5L, "_check/checklist.md", "정답은 12,500원", "text/markdown", 20, TaskFile.HIDDEN, true);
        when(files.findByTaskIdAndVisibilityOrderByPathAsc(5L, TaskFile.VISIBLE)).thenReturn(List.of(csv, pdf));
        when(files.findByTaskIdAndVisibilityOrderByPathAsc(5L, TaskFile.HIDDEN)).thenReturn(List.of(hidden));
        when(files.findByTaskIdAndPath(5L, "자료/sales.csv")).thenReturn(Optional.of(csv));
        when(files.findByTaskIdAndPath(5L, "자료/policy.pdf")).thenReturn(Optional.of(pdf));
        when(files.findByTaskIdAndPath(5L, "_check/checklist.md")).thenReturn(Optional.of(hidden));
        when(pages.findByTaskFileIdOrderByPageNoAsc(any())).thenReturn(List.of(new DocumentPage(1L, 1, "1쪽 환불 규정"), new DocumentPage(1L, 2, "2쪽 요금표: 기본 12,500원")));
        TaskQuestion q1 = new TaskQuestion(5L, "TASK", "SINGLE", 1, "기본 요금은?");
        q1.setPoints(5);
        TaskQuestion q2 = new TaskQuestion(5L, "TASK", "SHORT", 2, "10월 A 매출은?");
        when(questions.findByTaskIdAndStageOrderBySeqAsc(5L, "TASK")).thenReturn(List.of(q1, q2));
        when(choices.findByQuestionIdOrderByIdAsc(any())).thenReturn(List.of(new QuestionChoice(1L, 1, "12,500원", true), new QuestionChoice(1L, 2, "15,000원", false)));
        when(shortKeys.findByQuestionIdOrderByIdAsc(any())).thenReturn(List.of(new ShortAnswerKey(2L, "100"), new ShortAnswerKey(2L, "100만원")));
        return new TaskToolService(taskRepo, files, pages, questions, choices, shortKeys, defs);
    }

    @Test
    @DisplayName("list_task_files: 응시자에게 보인 파일만(숨은 파일 제외) 종류·크기·PDF 쪽 수와 함께")
    void listTaskFiles() {
        taskTools = taskSetup();
        when(pages.countByFiles(anyCollection())).thenReturn(java.util.Collections.singletonList(new Object[] {null, 2L}));
        String out = call(taskTools, "list_task_files", "{\"taskCode\":\"pricing-plan\"}");
        assertThat(out).contains("자료/sales.csv (text/csv, 40 bytes").contains("자료/policy.pdf (application/pdf, 9000 bytes, 2 pages)");
        assertThat(out).doesNotContain("checklist");
    }

    @Test
    @DisplayName("read_task_file: 텍스트는 줄 번호와 함께, PDF 는 쪽 단위로. 숨은 파일·없는 파일·없는 쪽은 오류")
    void readTaskFile() {
        taskTools = taskSetup();
        assertThat(call(taskTools, "read_task_file", "{\"taskCode\":\"pricing-plan\",\"path\":\"자료/sales.csv\"}")).contains("1| product,month,amount").contains("2| A,2026-10,100");
        String pdfAll = call(taskTools, "read_task_file", "{\"taskCode\":\"pricing-plan\",\"path\":\"자료/policy.pdf\"}");
        assertThat(pdfAll).contains("--- 1쪽 ---").contains("환불 규정").contains("--- 2쪽 ---");
        String page2 = call(taskTools, "read_task_file", "{\"taskCode\":\"pricing-plan\",\"path\":\"자료/policy.pdf\",\"page\":2}");
        assertThat(page2).contains("요금표").doesNotContain("환불");
        assertThatThrownBy(() -> call(taskTools, "read_task_file", "{\"taskCode\":\"pricing-plan\",\"path\":\"자료/policy.pdf\",\"page\":9}")).isInstanceOf(AgentToolException.class).hasMessageContaining("pages 1..2");
        assertThatThrownBy(() -> call(taskTools, "read_task_file", "{\"taskCode\":\"pricing-plan\",\"path\":\"_check/checklist.md\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("No such task file");
        assertThatThrownBy(() -> call(taskTools, "read_task_file", "{\"taskCode\":\"pricing-plan-live\",\"path\":\"자료/sales.csv\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("original task code");
        assertThatThrownBy(() -> call(taskTools, "list_task_files", "{\"taskCode\":\"nope\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("Task not found: nope");
    }

    @Test
    @DisplayName("get_answer_key: 숨은 파일, 문항별 정답(맞는 보기·인정 답안), 함정 정보를 모아 돌려준다")
    void getAnswerKey() {
        taskTools = taskSetup();
        when(defs.trapNotes("pricing-plan")).thenReturn("\n## 함정과 근거 (응시자는 보지 못함)\n- 함정: 환불 규정 예외\n");
        String key = call(taskTools, "get_answer_key", "{\"taskCode\":\"pricing-plan\"}");
        assertThat(key).contains("## Hidden files").contains("_check/checklist.md").contains("정답은 12,500원");
        assertThat(key).contains("Q1 [SINGLE, 5 pts] 기본 요금은?").contains("[correct] 1. 12,500원").contains("[wrong]   2. 15,000원");
        assertThat(key).contains("Q2 [SHORT] 10월 A 매출은?").contains("accepted answers: 100 | 100만원");
        assertThat(key).contains("함정: 환불 규정 예외");
    }

    // ── 계산 ─────────────────────────────

    @Test
    @DisplayName("query_csv: 조건에 맞는 행과 열 값·합계, 없는 열·없는 파일은 쓸 수 있는 이름을 알려 준다")
    void queryCsv() {
        TaskDefRepository d = mock(TaskDefRepository.class);
        when(d.materials("pricing-plan")).thenReturn(Map.of("자료/sales.csv", "product,month,amount\nA,2026-10,\"1,000\"\nA,2026-11,500\nB,2026-10,200\n"));
        when(d.materials("none")).thenThrow(new NoSuchElementException("없는 과제입니다"));
        var calc = new CalcToolService(d);

        String out = call(calc, "query_csv", "{\"taskCode\":\"pricing-plan\",\"path\":\"자료/sales.csv\",\"where\":\"product=A\",\"column\":\"amount\"}");
        assertThat(out).contains("columns: product | month | amount").contains("row 1: A | 2026-10 | 1,000").contains("row 2: A | 2026-11 | 500");
        assertThat(out).contains("2 matching row(s)").contains("numeric count=2 sum=1500").doesNotContain("B | 2026-10");
        assertThat(call(calc, "query_csv", "{\"taskCode\":\"pricing-plan\",\"path\":\"자료/sales.csv\"}")).contains("3 matching row(s)");

        assertThatThrownBy(() -> call(calc, "query_csv", "{\"taskCode\":\"pricing-plan\",\"path\":\"자료/sales.csv\",\"where\":\"price=1\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("Columns: product, month, amount");
        assertThatThrownBy(() -> call(calc, "query_csv", "{\"taskCode\":\"pricing-plan\",\"path\":\"자료/x.csv\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("CSV files: 자료/sales.csv");
        assertThatThrownBy(() -> call(calc, "query_csv", "{\"taskCode\":\"none\",\"path\":\"자료/x.csv\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("Task not found");
    }

    @Test
    @DisplayName("calc: 사칙·round·v(...) 로 CSV 칸을 읽어 계산하고, 정수는 소수점 없이. 해석 못 하는 식은 오류 메시지")
    void calc() {
        TaskDefRepository d = mock(TaskDefRepository.class);
        when(d.materials("pricing-plan")).thenReturn(Map.of("자료/sales.csv", "product,month,amount\nA,2026-10,\"1,000\"\nA,2026-11,500\n"));
        var calc = new CalcToolService(d);

        assertThat(call(calc, "calc", "{\"taskCode\":\"pricing-plan\",\"expr\":\"(1+2)*3\"}")).isEqualTo("9");
        assertThat(call(calc, "calc", "{\"taskCode\":\"pricing-plan\",\"expr\":\"round(10/3, 2)\"}")).isEqualTo("3.33");
        assertThat(call(calc, "calc", "{\"taskCode\":\"pricing-plan\",\"expr\":\"v(\\\"자료/sales.csv\\\", \\\"month=2026-10\\\", \\\"amount\\\") - v(\\\"자료/sales.csv\\\", \\\"month=2026-11\\\", \\\"amount\\\")\"}")).isEqualTo("500");
        assertThatThrownBy(() -> call(calc, "calc", "{\"taskCode\":\"pricing-plan\",\"expr\":\"1 +\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("Cannot evaluate");
        assertThatThrownBy(() -> call(calc, "calc", "{\"taskCode\":\"pricing-plan\",\"expr\":\"v(\\\"자료/sales.csv\\\", \\\"month=1999\\\", \\\"amount\\\")\"}")).isInstanceOf(AgentToolException.class).hasMessageContaining("0개");
    }

    @Test
    @DisplayName("모든 도구는 이름이 겹치지 않고, 영어 설명과 additionalProperties:false 인 엄격한 입력 스키마를 가진다")
    void toolDefinitionsAreStrictAndUnique() {
        List<AgentToolDto> all = new java.util.ArrayList<>();
        all.addAll(new AttemptToolService(null, null, JSON, null).tools());
        all.addAll(new TaskToolService(null, null, null, null, null, null, null).tools());
        all.addAll(new CalcToolService(null).tools());
        assertThat(all).extracting(AgentToolDto::name).containsExactlyInAnyOrder("read_transcript", "list_events", "read_event", "read_final_file", "diff_files",
                "list_task_files", "read_task_file", "get_answer_key", "query_csv", "calc");
        assertThat(all).extracting(AgentToolDto::name).doesNotHaveDuplicates();
        for (AgentToolDto t : all) {
            JsonNode s = args(t.inputSchema());
            assertThat(s.path("type").asText()).as(t.name()).isEqualTo("object");
            assertThat(s.path("additionalProperties").asBoolean(true)).as(t.name()).isFalse();
            assertThat(t.description().replace("자료", "")).as(t.name()).matches("[\\x00-\\x7F]+");
        }
    }
}
