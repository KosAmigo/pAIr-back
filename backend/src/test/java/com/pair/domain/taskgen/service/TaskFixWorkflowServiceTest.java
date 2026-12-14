package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.FixKindDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TaskFixDocDto;
import com.pair.domain.taskgen.dto.TaskFixEvalResponse;
import com.pair.domain.taskgen.dto.TaskFixFindingDto;
import com.pair.domain.taskgen.dto.TaskFixOptionsDto;
import com.pair.domain.taskgen.dto.TaskFixResultDto;
import com.pair.domain.taskgen.dto.TaskFixTaskDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 저장된 과제 고치기 워크플로: 18차 검토의 실제 지적으로 (a) 코드 수정, (b) 가짜 다시 쓰기, (c) 못 고침이 맞게 나오는지 본다 */
class TaskFixWorkflowServiceTest {

    private static final String REPORT = "자료/상품지원팀 진열 품의 보고서.pdf";

    private static String report(String date, String body) {
        return "문서 종류: 보고서\n회사명: 대성상사\n문서번호: 상품-2026-1111\n작성일: " + date + "\n작성 부서: 상품지원팀\n\n" + body;
    }

    private static final String TABLE = "## 2. 현황\n\n| 항목 | 상태 | 담당 | 기한 |\n|---|---|---|---|\n| 진열 | 검토 | 박도현 | 2026-10-15 |\n| 입고 | 검토 | 박도현 | 2026-10-18 |\n\n";
    private static final String TAIL = "## 3. 검토·분석\n입고 전표를 대조함.\n\n## 4. 건의\n다음 점검을 진행함.";
    private static final String SUMMARY = "## 1. 요약\n마감 대조에서는 2026-10-22 강예린 주임이 제출본을 확인함.\n\n";

    private static TaskFixTaskDto task(List<TaskFixDocDto> docs) {
        return new TaskFixTaskDto("t", "BIZ", docs, Map.of(), List.of(), List.of());
    }

    private static TaskFixDocDto doc(String path, String kind, String... pages) {
        return new TaskFixDocDto(path, "", kind, List.of(pages));
    }

    private static TaskFixWorkflowService workflow(TaskFixRewriteService rewriter) {
        return new TaskFixWorkflowService(new TaskFixCheckService(List.of()), rewriter);
    }

    private static final TaskFixRewriteService NEVER = (instruction, text) -> {
        throw new AssertionError("모델을 부르면 안 되는 지적인데 불렀습니다");
    };

    private static GenCheckResultDto check(List<GenCheckResultDto> list, String name) {
        return list.stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
    }

    // ---- (a) 코드로 고침 ----

    @Test
    @DisplayName("a: 날짜 어긋남은 코드가 작성일과 기한을 고치고 모델은 부르지 않는다")
    void dateIsFixedByCode() {
        var t = task(List.of(doc(REPORT, "보고서", report("2026-10-09", SUMMARY + TABLE + TAIL))));
        var finding = new TaskFixFindingDto(FixKindDto.DATE, "상품지원팀 진열 품의 보고서.pdf", "작성일 뒤의 날짜를 한 일로 씀", Map.of());
        var r = workflow(NEVER).run(t, List.of(finding), null);
        assertThat(check(r.checksBefore(), TaskFixCheckService.DATE).ok()).isFalse();
        assertThat(r.findings().getFirst().status()).isEqualTo(TaskFixResultDto.FIXED);
        assertThat(r.findings().getFirst().way()).isEqualTo(FixKindDto.Way.CODE);
        assertThat(check(r.checksAfter(), TaskFixCheckService.DATE).ok()).as(check(r.checksAfter(), TaskFixCheckService.DATE).detail()).isTrue();
        assertThat(r.changes()).hasSize(1);
        assertThat(r.changes().getFirst().diff()).anyMatch(l -> l.startsWith("- 작성일: 2026-10-09")).anyMatch(l -> l.startsWith("+ 작성일: 2026-10-22"));
        assertThat(r.rewrites()).isZero();
        assertThat(r.costUsd()).isZero();
    }

    @Test
    @DisplayName("a: 요구사항 번호가 겹치고 한 줄에 붙은 것은 코드가 나누고 다시 매긴다")
    void requirementNumbersAreFixed() {
        var req = doc("requirements", null, "1. 표를 읽습니다.\n2. 계산합니다.", "3. 계산 근거를 표의 값과 일치시키고, 4. 단위와 반올림 기준을 밝힙니다. 4. 먼저 진행할 안내와 그 이유를 적습니다.");
        var finding = new TaskFixFindingDto(FixKindDto.REQUIREMENT_FORMAT, "requirements", "번호가 겹치고 한 줄에 붙음", Map.of());
        var r = workflow(NEVER).run(task(List.of(req)), List.of(finding), null);
        assertThat(check(r.checksBefore(), TaskFixCheckService.REQUIREMENTS).ok()).isFalse();
        assertThat(r.findings().getFirst().status()).isEqualTo(TaskFixResultDto.FIXED);
        assertThat(check(r.checksAfter(), TaskFixCheckService.REQUIREMENTS).ok()).isTrue();
        assertThat(r.changes().getFirst().after()).contains("1. 표를 읽습니다.").contains("5. 먼저 진행할 안내와 그 이유를 적습니다.").doesNotContain("4. 4.");
    }

    @Test
    @DisplayName("a: 문항 근거 파일 표시는 지적이 준 값으로 고치고, 과제에 없는 파일이 남으면 못 고친다")
    void sourcesAreFixed() {
        var t = new TaskFixTaskDto("t", "BIZ", List.of(), Map.of("2200", List.of("자료/창구 접수표.csv")), List.of("자료/소요 수치표.csv", "자료/사업지원팀 10월 운영 보고서.pdf", "자료/창구 접수표.csv"), List.of());
        var fix = new TaskFixFindingDto(FixKindDto.SOURCES, "", "근거 파일 표시가 틀림", Map.of("question", "2200", "files", "자료/소요 수치표.csv,자료/사업지원팀 10월 운영 보고서.pdf"));
        var r = workflow(NEVER).run(t, List.of(fix), null);
        assertThat(r.findings().getFirst().status()).isEqualTo(TaskFixResultDto.FIXED);
        assertThat(check(r.checksBefore(), TaskFixCheckService.SOURCES).ok()).isFalse();
        assertThat(check(r.checksAfter(), TaskFixCheckService.SOURCES).ok()).isTrue();
        var bad = new TaskFixFindingDto(FixKindDto.SOURCES, "", "없는 파일", Map.of("question", "2200", "files", "자료/없는 파일.csv,자료/창구 접수표.csv"));
        assertThat(workflow(NEVER).run(t, List.of(bad), null).findings().getFirst().status()).isEqualTo(TaskFixResultDto.UNFIXED);
    }

    // ---- (b) 가짜 다시 쓰기 ----

    @Test
    @DisplayName("b: 코드로 안 풀리는 소제목 빠짐은 그 문서만 다시 쓰고 검사로 확인한다")
    void missingHeadingEscalatesToRewrite() {
        var t = task(List.of(doc(REPORT, "보고서", report("2026-10-23", TABLE + TAIL)), doc("자료/다른 문서.pdf", "보고서", "그대로 둠")));
        var finding = new TaskFixFindingDto(FixKindDto.HEADING, "상품지원팀 진열 품의 보고서.pdf", "'1. 요약' 소제목과 내용이 없음", Map.of());
        List<String> instructions = new ArrayList<>();
        TaskFixRewriteService fake = (instruction, text) -> {
            instructions.add(instruction);
            return new TaskFixRewriteService.Rewritten(text.replace("## 2. 현황", "## 1. 요약\n제출본을 정리함.\n\n## 2. 현황"), 0.01);
        };
        var r = workflow(fake).run(t, List.of(finding), null);
        assertThat(instructions).hasSize(1);
        assertThat(instructions.getFirst()).contains("요약").contains("코드로 안 풀려");
        assertThat(r.rewrites()).isEqualTo(1);
        assertThat(r.costUsd()).isEqualTo(0.01);
        assertThat(r.findings().getFirst().status()).as(r.findings().getFirst().note()).isEqualTo(TaskFixResultDto.FIXED);
        assertThat(r.changes()).hasSize(1).allMatch(c -> c.path().equals(REPORT));
        assertThat(r.changes().getFirst().diff()).contains("+ ## 1. 요약", "+ 제출본을 정리함.");
    }

    @Test
    @DisplayName("b: 다시 쓴 글의 숫자가 바뀌면 거절하고 공개 안 함")
    void rewriteThatChangesNumbersIsRefused() {
        var t = task(List.of(doc("question:2154", null, "9월 오솔 전단의 제작비 지원액으로 기록된 금액은 얼마입니까?")));
        var finding = new TaskFixFindingDto(FixKindDto.REWRITE, "question:2154", "'기록된'을 '산정되는'으로", Map.of());
        var r = workflow((i, text) -> new TaskFixRewriteService.Rewritten("10월 오솔 전단의 제작비 지원액으로 산정되는 금액은 얼마입니까?", 0.01)).run(t, List.of(finding), null);
        assertThat(r.findings().getFirst().status()).isEqualTo(TaskFixResultDto.UNFIXED);
        assertThat(r.findings().getFirst().note()).contains("숫자");
        assertThat(r.verdict()).isEqualTo(TaskFixResultDto.HIDE);
        assertThat(r.changes()).isEmpty();
        var ok = workflow((i, text) -> new TaskFixRewriteService.Rewritten(text.replace("기록된", "산정되는"), 0.01)).run(t, List.of(finding), null);
        assertThat(ok.findings().getFirst().status()).isEqualTo(TaskFixResultDto.FIXED);
        assertThat(ok.changes().getFirst().after()).contains("산정되는");
    }

    @Test
    @DisplayName("b: 다시 쓴 글의 날짜가 바뀌거나 원문과 같으면 거절하고 공개 안 함")
    void rewriteThatChangesDatesOrNothingIsRefused() {
        var t = task(List.of(doc("question:2154", null, "2026-10-22 오솔 전단의 제작비 지원액으로 기록된 금액은 얼마입니까?")));
        var finding = new TaskFixFindingDto(FixKindDto.REWRITE, "question:2154", "'기록된'을 '산정되는'으로", Map.of());
        var dated = workflow((i, text) -> new TaskFixRewriteService.Rewritten(text.replace("2026-10-22", "2026-10-23").replace("기록된", "산정되는"), 0.01)).run(t, List.of(finding), null);
        assertThat(dated.findings().getFirst().status()).isEqualTo(TaskFixResultDto.UNFIXED);
        assertThat(dated.findings().getFirst().note()).contains("날짜");
        assertThat(dated.changes()).isEmpty();
        var same = workflow((i, text) -> new TaskFixRewriteService.Rewritten(text, 0.01)).run(t, List.of(finding), null);
        assertThat(same.findings().getFirst().status()).isEqualTo(TaskFixResultDto.UNFIXED);
        assertThat(same.findings().getFirst().note()).contains("원문과 같아");
        assertThat(same.verdict()).isEqualTo(TaskFixResultDto.HIDE);
    }

    @Test
    @DisplayName("b: 개발 과제는 세 언어판에 같은 수정을 적용하고 모델은 한 번만 부른다")
    void sameRewriteAppliesToAllLanguageVariants() {
        String text = "한유진: AP-1042 접수 건부터 이야기하겠습니다. 한유진: 4월 27일에 안내판 주문이 들어왔습니다.";
        var docs = new ArrayList<TaskFixDocDto>();
        for (String lang : List.of("JAVA", "PYTHON", "CPP")) docs.add(new TaskFixDocDto("docs/meeting-0502.md", lang, null, List.of(text)));
        docs.add(new TaskFixDocDto("docs/handling-rules.md", "JAVA", null, List.of("규칙 문서")));
        AtomicInteger calls = new AtomicInteger();
        TaskFixRewriteService fake = (i, t) -> {
            calls.incrementAndGet();
            return new TaskFixRewriteService.Rewritten("한유진: AP-1042 접수 건부터 이야기하겠습니다. 4월 27일에 안내판 주문이 들어왔습니다.", 0.02);
        };
        var finding = new TaskFixFindingDto(FixKindDto.REWRITE, "docs/meeting-0502.md", "화자 이름이 한 줄에 두 번 나옴", Map.of());
        var r = workflow(fake).run(task(docs), List.of(finding), null);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(r.changes()).hasSize(3).allMatch(c -> c.path().equals("docs/meeting-0502.md")).extracting(c -> c.language()).containsExactlyInAnyOrder("JAVA", "PYTHON", "CPP");
        assertThat(r.findings().getFirst().status()).isEqualTo(TaskFixResultDto.FIXED);
    }

    @Test
    @DisplayName("b: 다시 쓰기 횟수나 비용 예산을 넘으면 멈추고 공개 안 함")
    void budgetStopsRewrites() {
        var t = task(List.of(doc("docs/a.md", null, "첫 글"), doc("docs/b.md", null, "둘째 글")));
        var findings = List.of(new TaskFixFindingDto(FixKindDto.REWRITE, "docs/a.md", "고침", Map.of()), new TaskFixFindingDto(FixKindDto.REWRITE, "docs/b.md", "고침", Map.of()));
        AtomicInteger calls = new AtomicInteger();
        TaskFixRewriteService fake = (i, text) -> {
            calls.incrementAndGet();
            return new TaskFixRewriteService.Rewritten(text + " 고침", 0.30);
        };
        var r = workflow(fake).run(t, findings, new TaskFixOptionsDto(5, 0.25, null));
        assertThat(calls.get()).isEqualTo(1);
        assertThat(r.stoppedByBudget()).isTrue();
        assertThat(r.verdict()).isEqualTo(TaskFixResultDto.HIDE);
        assertThat(r.findings().get(1).status()).isEqualTo(TaskFixResultDto.UNFIXED);
        var zero = workflow(fake).run(t, findings, new TaskFixOptionsDto(0, null, null));
        assertThat(zero.stoppedByBudget()).isTrue();
        assertThat(calls.get()).isEqualTo(1);
    }

    // ---- (c) 못 고침 ----

    @Test
    @DisplayName("c: 숨은 사례, 정답 키, CSV, 함정 설계, 새 사실이 필요한 지적은 바로 공개 안 함이고 아무것도 고치지 않는다")
    void unfixableFindingsHideImmediately() {
        var t = task(List.of(doc("docs/a.md", null, "그대로 둘 글")));
        for (FixKindDto kind : List.of(FixKindDto.HIDDEN_CASE, FixKindDto.ANSWER_KEY, FixKindDto.ANSWER_CODE, FixKindDto.CSV_NUMBER, FixKindDto.TRAP_DESIGN, FixKindDto.NEW_FACTS)) {
            var r = workflow(NEVER).run(t, List.of(new TaskFixFindingDto(kind, "x", "고칠 수 없음", Map.of()), new TaskFixFindingDto(FixKindDto.REWRITE, "docs/a.md", "다시 쓰기", Map.of())), null);
            assertThat(r.verdict()).as(kind.name()).isEqualTo(TaskFixResultDto.HIDE);
            assertThat(r.findings().get(0).status()).isEqualTo(TaskFixResultDto.REFUSED);
            assertThat(r.findings().get(1).status()).isEqualTo(TaskFixResultDto.SKIPPED);
            assertThat(r.changes()).isEmpty();
            assertThat(r.rewrites()).isZero();
        }
    }

    // ---- 검사와 유료 자리 ----

    @Test
    @DisplayName("run_checks: 유료 AI 검사는 기본 꺼짐이고, 켜면 구현이 있을 때만 돈다")
    void paidChecksAreOffByDefault() {
        var t = task(List.of(doc(REPORT, "보고서", report("2026-10-22", SUMMARY + TABLE + TAIL))));
        var checks = new TaskFixCheckService(List.of());
        var off = checks.run(t, Set.of());
        for (String name : TaskFixCheckService.PAID_NAMES) {
            assertThat(check(off, name).ok()).isTrue();
            assertThat(check(off, name).level()).isEqualTo(GenCheckResultDto.INFO);
        }
        assertThat(check(checks.run(t, Set.of(TaskFixCheckService.LEAK)), TaskFixCheckService.LEAK).level()).isEqualTo(GenCheckResultDto.WARN);
        TaskFixPaidCheckService leak = new TaskFixPaidCheckService() {
            @Override public String name() { return TaskFixCheckService.LEAK; }
            @Override public GenCheckResultDto run(TaskFixTaskDto task) { return new GenCheckResultDto(TaskFixCheckService.LEAK, false, "노출"); }
        };
        assertThat(new TaskFixCheckService(List.of(leak)).run(t, Set.of(TaskFixCheckService.LEAK)).stream().filter(c -> c.needsRegeneration()).map(GenCheckResultDto::name)).contains(TaskFixCheckService.LEAK);
    }

    // ---- 평가 세트 ----

    @Test
    @DisplayName("평가 세트 18차: 지적 25개가 코드 8, 다시 쓰기 11, 못 고침 6으로 나뉘고 정답 값이 없다")
    void evalSetClassification() throws Exception {
        var service = new TaskFixEvalService(workflow(NEVER), null, new ObjectMapper(), "", "");
        var set = service.load(null);
        assertThat(set.cases()).hasSize(11);
        TaskFixEvalResponse r = service.run(set, code -> null, null, null);
        assertThat(r.findings()).isEqualTo(25);
        assertThat(r.ways()).containsEntry("CODE", 8).containsEntry("REWRITE", 11).containsEntry("NONE", 6);
        assertThat(r.verdicts()).containsEntry(TaskFixResultDto.HIDE, 6);
        assertThat(set.cases().stream().filter(c -> c.track().equals("BIZ")).mapToInt(c -> c.findings().size()).sum()).isEqualTo(15);
        assertThat(set.cases().stream().filter(c -> c.track().equals("DEV")).mapToInt(c -> c.findings().size()).sum()).isEqualTo(10);
    }
}
