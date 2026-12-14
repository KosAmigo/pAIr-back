package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.exception.AgentToolException;
import com.pair.domain.taskgen.dto.FixKindDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixFindingDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 과제 수정 에이전트의 도구: 정확히 한 곳만 바꾸기, 거부 규칙, 세 언어판 동시 적용, 소제목 추가, 제출 검문 */
class TaskFixToolServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REPORT = "자료/상품지원팀 진열 품의 보고서.pdf";
    private static final String HEAD = "문서 종류: 보고서\n회사명: 대성상사\n문서번호: 상품-2026-1111\n작성일: 2026-10-09\n작성 부서: 상품지원팀\n\n";
    private static final String BODY = "## 1. 요약\n마감 대조에서는 2026-10-22 강예린 주임이 제출본을 확인함.\n\n## 2. 건의\n다음 점검을 진행함. 다음 점검을 진행함.";

    private static TaskFixTaskDto task(List<TaskFixDocDto> docs, Map<String, List<String>> sources, List<String> files) {
        return new TaskFixTaskDto("t", "BIZ", docs, sources, files, List.of());
    }

    private static TaskFixToolService service(TaskFixTaskDto t, List<TaskFixFindingDto> findings, TaskFixRewriteService rewriter) {
        return new TaskFixToolService(t, findings, new TaskFixCheckService(List.of()), rewriter, 2, 0.2);
    }

    private static final TaskFixRewriteService NEVER = (i, t) -> {
        throw new AssertionError("모델을 부르면 안 됨");
    };

    private static TaskFixDocDto report(String body) {
        return new TaskFixDocDto(REPORT, "", "보고서", List.of(HEAD + body));
    }

    /** 도구를 이름으로 불러 결과 글을 돌려준다. 거절(AgentToolException)은 "ERR: 글"로 */
    private static String call(TaskFixToolService s, String tool, String args) {
        AgentToolDto t = s.tools().stream().filter(x -> x.name().equals(tool)).findFirst().orElseThrow();
        try {
            JsonNode a = JSON.readTree(args);
            return t.handler().apply(a);
        } catch (AgentToolException e) {
            return "ERR: " + e.getMessage();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String edit(String file, String find, String replace) {
        return JSON.createObjectNode().put("file", file).put("find", find).put("replace", replace).toString();
    }

    @Test
    @DisplayName("edit_text: 바꿀 글이 정확히 한 곳일 때만 바꾸고, 없거나 여러 곳이면 거절한다")
    void editTextExactlyOnePlace() {
        var s = service(task(List.of(report(BODY)), Map.of(), List.of()), List.of(), NEVER);
        assertThat(call(s, "edit_text", edit(REPORT, "다음 점검을 진행함.", "x"))).startsWith("ERR").contains("2 times");
        assertThat(call(s, "edit_text", edit(REPORT, "없는 문장", "x"))).startsWith("ERR").contains("not found");
        assertThat(call(s, "edit_text", edit(REPORT, "제출본을 확인함", "제출본을 확인했음"))).startsWith("OK");
        assertThat(s.task().docs().getFirst().pages().getFirst()).contains("제출본을 확인했음").doesNotContain("제출본을 확인함");
    }

    @Test
    @DisplayName("edit_text: 숫자와 날짜, 머리 정보, 소제목이 바뀌거나 라벨이 남으면 거절하고 글은 그대로다")
    void editTextRefusesFactChanges() {
        var s = service(task(List.of(report(BODY)), Map.of(), List.of()), List.of(), NEVER);
        String before = s.task().docs().getFirst().pages().getFirst();
        assertThat(call(s, "edit_text", edit(REPORT, "2026-10-22", "2026-10-23"))).startsWith("ERR").contains("numbers or dates");
        assertThat(call(s, "edit_text", edit(REPORT, "대성상사", "다른상사"))).startsWith("ERR").contains("머리 정보");
        assertThat(call(s, "edit_text", edit(REPORT, "## 2. 건의", "## 2. 정리"))).startsWith("ERR").contains("소제목");
        assertThat(call(s, "edit_text", edit(REPORT, "강예린 주임이", "[문제 수정 결과] 강예린 주임이"))).startsWith("ERR").contains("라벨");
        assertThat(s.task().docs().getFirst().pages().getFirst()).isEqualTo(before);
    }

    @Test
    @DisplayName("edit_text: 정답 키, 숨은 사례, 정답 코드, CSV 는 거부한다")
    void editTextRefusesProtectedTargets() {
        var docs = List.of(new TaskFixDocDto("자료/소요 수치표.csv", "", null, List.of("월,금액\n10월,1000")),
                new TaskFixDocDto("tests/required/case1.in", "", null, List.of("3\n1 2 3")), new TaskFixDocDto("src/Main.java", "JAVA", null, List.of("class Main {}")),
                new TaskFixDocDto("answer_key", "", null, List.of("정답 42")));
        var s = service(task(docs, Map.of(), List.of()), List.of(), NEVER);
        for (String path : List.of("자료/소요 수치표.csv", "tests/required/case1.in", "src/Main.java", "answer_key")) {
            assertThat(call(s, "edit_text", edit(path, "1", "2"))).as(path).startsWith("ERR").contains("cannot be edited");
        }
        assertThat(call(s, "edit_text", edit("answers.json", "1", "2"))).startsWith("ERR").contains("not editable");
    }

    @Test
    @DisplayName("edit_text: 개발 과제는 세 언어판에 같이 적용하고, 한 언어판에만 있는 글은 거절한다")
    void editTextAppliesToAllLanguageVersions() {
        var docs = new java.util.ArrayList<TaskFixDocDto>();
        for (String lang : List.of("JAVA", "PYTHON", "CPP")) docs.add(new TaskFixDocDto("docs/meeting.md", lang, null, List.of("## 1. 회의\n호칭을 정리함. 박도현 팀장이 확인함.")));
        var s = service(task(docs, Map.of(), List.of()), List.of(), NEVER);
        String ok = call(s, "edit_text", edit("docs/meeting.md", "박도현 팀장이 확인함", "박도현이 확인함"));
        assertThat(ok).startsWith("OK").contains("JAVA", "PYTHON", "CPP");
        assertThat(s.task().docs()).allSatisfy(d -> assertThat(d.pages().getFirst()).contains("박도현이 확인함"));

        var mixed = service(task(List.of(docs.get(0), new TaskFixDocDto("docs/meeting.md", "PYTHON", null, List.of("## 1. 회의\n다른 글."))), Map.of(), List.of()), List.of(), NEVER);
        assertThat(call(mixed, "edit_text", edit("docs/meeting.md", "박도현 팀장이 확인함", "박도현이 확인함"))).startsWith("ERR").contains("PYTHON");
        assertThat(call(mixed, "edit_text", "{\"file\":\"docs/meeting.md\",\"find\":\"박도현 팀장이 확인함\",\"replace\":\"박도현이 확인함\",\"language\":\"JAVA\"}")).startsWith("OK");
    }

    @Test
    @DisplayName("add_heading: 문서의 소제목 모양(## N. )으로 넣고 뒤 번호를 다시 매기며, 새 숫자나 빈 본문은 거절한다")
    void addHeadingKeepsShape() {
        var s = service(task(List.of(report(BODY)), Map.of(), List.of()), List.of(), NEVER);
        String lines = call(s, "read_doc", "{\"file\":\"" + REPORT + "\"}");
        int before = Integer.parseInt(lines.lines().filter(l -> l.contains("## 2. 건의")).findFirst().orElseThrow().split("\\|")[0].strip());
        String add = "{\"file\":\"" + REPORT + "\",\"beforeLine\":" + before + ",\"heading\":\"제출 확인\",\"body\":\"강예린 주임이 제출본을 확인함.\"}";
        assertThat(call(s, "add_heading", add)).startsWith("OK");
        String page = s.task().docs().getFirst().pages().getFirst();
        assertThat(page).startsWith(HEAD).contains("## 2. 제출 확인\n\n강예린 주임이 제출본을 확인함.").contains("## 3. 건의").doesNotContain("## 2. 건의");

        var t = service(task(List.of(report(BODY)), Map.of(), List.of()), List.of(), NEVER);
        assertThat(call(t, "add_heading", add.replace("강예린 주임이 제출본을 확인함.", "강예린 주임이 9999건 확인함."))).startsWith("ERR").contains("numbers");
        assertThat(call(t, "add_heading", add.replace("강예린 주임이 제출본을 확인함.", "   "))).startsWith("ERR").contains("body");
        assertThat(call(t, "add_heading", add.replace("제출 확인", "요약"))).startsWith("ERR").contains("already exists");
        assertThat(call(t, "add_heading", add.replace("\"beforeLine\":" + before, "\"beforeLine\":1"))).startsWith("OK");
        assertThat(t.task().docs().getFirst().pages().getFirst()).startsWith(HEAD + "## 1. 제출 확인").contains("## 2. 요약").contains("## 3. 건의");
    }

    @Test
    @DisplayName("add_heading: 과제의 어느 글에도 없는 낱말로 새 문장을 쓰면 거절한다")
    void addHeadingRefusesUnknownWords() {
        var s = service(task(List.of(report(BODY)), Map.of(), List.of()), List.of(), NEVER);
        String add = "{\"file\":\"" + REPORT + "\",\"beforeLine\":1,\"heading\":\"제출 확인\",\"body\":\"담당자는 신규 위험을 평가하여 재발 방지책을 권고함.\"}";
        assertThat(call(s, "add_heading", add)).startsWith("ERR").contains("appear nowhere");
    }

    private static final String DATE_FINDING_FILE = "자료/다른 문서.pdf";

    @Test
    @DisplayName("fix_dates: 날짜 지적이 가리키지 않은 문서는 거절하고, 가리킨 문서는 고친다")
    void fixDatesOnlyForNamedDocument() {
        var other = new TaskFixDocDto(DATE_FINDING_FILE, "", "보고서", List.of(HEAD + BODY));
        var finding = new TaskFixFindingDto(FixKindDto.DATE, REPORT, "작성일 뒤의 날짜를 한 일로 씀", Map.of());
        var s = service(task(List.of(report(BODY), other), Map.of(), List.of()), List.of(finding), NEVER);
        assertThat(call(s, "fix_dates", "{\"file\":\"" + DATE_FINDING_FILE + "\"}")).startsWith("ERR").contains("only for a document that a DATE finding names");
        assertThat(s.task().docs().get(1).pages().getFirst()).isEqualTo(HEAD + BODY);
    }

    @Test
    @DisplayName("rewrite_section: 그 소제목 부분만 다시 쓰고, 숫자가 바뀌거나 라벨이 새면 거절하며, 횟수 예산을 넘으면 멈춘다")
    void rewriteSectionGuarded() {
        AtomicInteger seen = new AtomicInteger();
        String[] answers = {"## 2. 건의\n다음 점검을 진행함.", "## 2. 건의\n다음 점검을 3번 진행함.", "## 2. 건의\n[문제 수정 결과] 다음 점검을 진행함.", "## 2. 건의\n다음 점검을 진행함. 이후 확인함."};
        TaskFixRewriteService fake = (i, text) -> {
            assertThat(text).startsWith("## 2. 건의").doesNotContain("문서 종류:").doesNotContain("## 1. 요약");
            return new TaskFixRewriteService.Rewritten(answers[seen.getAndIncrement()], 0.01);
        };
        var s = service(task(List.of(report(BODY)), Map.of(), List.of()), List.of(), fake);
        String args = "{\"file\":\"" + REPORT + "\",\"heading\":\"건의\",\"instruction\":\"반복 문장을 합친다\"}";
        assertThat(call(s, "rewrite_section", args)).startsWith("OK");
        assertThat(s.task().docs().getFirst().pages().getFirst()).startsWith(HEAD).contains("## 1. 요약").endsWith("다음 점검을 진행함.");
        assertThat(call(s, "rewrite_section", args)).startsWith("ERR").contains("numbers");
        assertThat(call(s, "rewrite_section", args)).startsWith("ERR").contains("Rewrite budget");
        assertThat(s.rewrites()).isEqualTo(2);
        assertThat(s.rewriteCost()).isEqualTo(0.02);
        assertThat(call(s, "rewrite_section", args.replace("건의", "없는 소제목"))).startsWith("ERR");
    }

    @Test
    @DisplayName("rewrite_section: 라벨이 새는 다시 쓰기는 거절하고 글은 그대로다")
    void rewriteSectionRejectsLabels() {
        var s = new TaskFixToolService(task(List.of(report(BODY)), Map.of(), List.of()), List.of(), new TaskFixCheckService(List.of()),
                (i, t) -> new TaskFixRewriteService.Rewritten("## 2. 건의\n[문제 수정 결과] 다음 점검을 진행함.", 0.01), 3, 0.2);
        String before = s.task().docs().getFirst().pages().getFirst();
        assertThat(call(s, "rewrite_section", "{\"file\":\"" + REPORT + "\",\"heading\":\"건의\",\"instruction\":\"x\"}")).startsWith("ERR").contains("라벨");
        assertThat(s.task().docs().getFirst().pages().getFirst()).isEqualTo(before);
    }

    @Test
    @DisplayName("set_question_sources: 과제에 없는 파일은 거부하고, 있는 파일이면 바꾼다")
    void sourcesRefuseUnknownFiles() {
        var s = service(task(List.of(), Map.of("2200", List.of("자료/a.csv")), List.of("자료/a.csv", "자료/b.pdf")), List.of(), NEVER);
        assertThat(call(s, "set_question_sources", "{\"question\":\"2200\",\"files\":[\"자료/a.csv\",\"자료/없음.csv\"]}")).startsWith("ERR").contains("not in the task");
        assertThat(call(s, "set_question_sources", "{\"question\":\"2200\",\"files\":[\"자료/a.csv\",\"자료/b.pdf\"]}")).startsWith("OK");
        assertThat(s.task().questionSources().get("2200")).containsExactly("자료/a.csv", "자료/b.pdf");
        assertThat(call(s, "set_question_sources", "{\"question\":\"9\",\"files\":[\"자료/a.csv\"]}")).startsWith("ERR").contains("No question");
    }

    @Test
    @DisplayName("submit_fix 검문: 공개 후보는 run_checks 를 안 했거나, 그 뒤 글이 바뀌었거나, 검사가 실패하거나, 못 고치는 지적이 있으면 거절한다")
    void submitGate() {
        var good = new TaskFixDocDto(TaskFixDocDto.REQUIREMENTS, "", null, List.of("1. 첫째 요구", "2. 둘째 요구"));
        var s = service(task(List.of(good), Map.of(), List.of()), List.of(), NEVER);
        JsonNode publish = JSON.createObjectNode().put("verdict", TaskFixResultDto.PUBLISH);
        JsonNode hide = JSON.createObjectNode().put("verdict", TaskFixResultDto.HIDE);
        assertThat(s.gate(hide)).isNull();
        assertThat(s.gate(publish)).contains("never been called");
        call(s, "run_checks", "{}");
        assertThat(s.gate(publish)).isNull();
        call(s, "edit_text", edit("requirements", "첫째 요구", "첫째 요구사항"));
        assertThat(s.gate(publish)).contains("changed after the last run_checks");

        var bad = new TaskFixDocDto(TaskFixDocDto.REQUIREMENTS, "", null, List.of("1. 첫째", "1. 둘째"));
        var b = service(task(List.of(bad), Map.of(), List.of()), List.of(), NEVER);
        assertThat(call(b, "run_checks", "{}")).contains("[FAIL] 요구사항 형식");
        assertThat(b.gate(publish)).contains("still fails").contains("요구사항 형식");

        var none = service(task(List.of(good), Map.of(), List.of()), List.of(new TaskFixFindingDto(FixKindDto.HIDDEN_CASE, "tests/x", "", Map.of())), NEVER);
        call(none, "run_checks", "{}");
        assertThat(none.gate(publish)).contains("HIDDEN_CASE").contains("공개 안 함");
    }

    @Test
    @DisplayName("conclude: 못 고치는 지적은 REFUSED, 고쳤다고 했으나 검사에 남은 지적은 UNFIXED, 판정 없이 끝나면 공개 안 함")
    void concludeMapsFindings() throws Exception {
        var doc = report(BODY);
        var findings = List.of(new TaskFixFindingDto(FixKindDto.HEADING, REPORT, "", Map.of()), new TaskFixFindingDto(FixKindDto.TRAP_DESIGN, "src", "", Map.of()),
                new TaskFixFindingDto(FixKindDto.REWRITE, REPORT, "중복 문장", Map.of()));
        var s = service(task(List.of(doc), Map.of(), List.of()), findings, NEVER);
        call(s, "edit_text", edit(REPORT, "다음 점검을 진행함. 다음 점검을 진행함.", "다음 점검을 진행함."));
        var agent = new TaskFixResultDto.Agent(7L, 3, 5, 100, 10, 0.01, null, true, null);
        JsonNode verdict = JSON.readTree("{\"verdict\":\"공개 안 함\",\"fixed\":[1,3],\"unfixed\":[{\"finding\":2,\"why\":\"함정\"}],\"reason\":\"함정 지적\"}");
        var r = s.conclude(verdict, null, List.of(), agent, 0.01);
        assertThat(r.verdict()).isEqualTo(TaskFixResultDto.HIDE);
        assertThat(r.findings().get(1).status()).isEqualTo(TaskFixResultDto.REFUSED);
        assertThat(r.findings().get(2).status()).isEqualTo(TaskFixResultDto.FIXED);
        assertThat(r.changes()).hasSize(1);
        assertThat(r.agent().runId()).isEqualTo(7L);

        var none = s.conclude(null, "step budget exceeded (40 model calls)", List.of(), agent, 0.01);
        assertThat(none.verdict()).isEqualTo(TaskFixResultDto.HIDE);
        assertThat(none.stoppedByBudget()).isTrue();
        assertThat(none.reasons().getFirst()).contains("판정 없이 끝남");
    }

    @Test
    @DisplayName("fix_shape: 표 줄이 많은 문서는 코드가 줄이고, 문서가 아닌 글이나 줄일 것이 없는 글은 알려 준다")
    void fixShapeCutsRows() {
        StringBuilder rows = new StringBuilder("## 1. 현황\n\n| 항목 | 값 |\n|---|---|\n");
        for (int i = 0; i < 24; i++) rows.append("| 항목").append(i).append(" | 확인 |\n");
        var s = service(task(List.of(report(rows.toString()), new TaskFixDocDto(TaskFixDocDto.DESCRIPTION, "", null, List.of("설명"))), Map.of(), List.of()), List.of(), NEVER);
        assertThat(call(s, "fix_shape", "{\"file\":\"" + REPORT + "\"}")).startsWith("OK");
        long after = s.task().docs().getFirst().pages().getFirst().lines().filter(l -> l.startsWith("|") && !l.contains("---")).count();
        assertThat(after).isLessThanOrEqualTo(DocKindService.MAX_TABLE_ROWS);
        assertThat(call(s, "fix_shape", "{\"file\":\"" + REPORT + "\"}")).startsWith("No change");
        assertThat(call(s, "fix_shape", "{\"file\":\"description\"}")).startsWith("ERR");
    }

    @Test
    @DisplayName("list_docs 와 read_doc 과 search: 줄 번호와 언어판을 보여 준다")
    void readTools() {
        var docs = new LinkedHashMap<String, String>();
        docs.put("JAVA", "## 1. 회의\n박도현이 확인함.");
        var list = docs.entrySet().stream().map(e -> new TaskFixDocDto("docs/m.md", e.getKey(), null, List.of(e.getValue()))).toList();
        var s = service(task(list, Map.of(), List.of("docs/m.md")), List.of(), NEVER);
        assertThat(call(s, "list_docs", "{}")).contains("docs/m.md [JAVA]").contains("lines=2");
        assertThat(call(s, "read_doc", "{\"file\":\"docs/m.md\"}")).contains("1| ## 1. 회의").contains("2| 박도현이 확인함.");
        assertThat(call(s, "search", "{\"query\":\"박도현\"}")).contains("docs/m.md[JAVA]:2|");
        assertThat(call(s, "read_doc", "{\"file\":\"없는.md\"}")).startsWith("ERR").contains("No such text");
    }
}
