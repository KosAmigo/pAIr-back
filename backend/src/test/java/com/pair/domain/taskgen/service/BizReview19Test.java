package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 19차 검토(2026-12-10) 반영: 날짜 검사 오탐, 표 줄 줄이기, 구조와 문체 분리, 반복 실패는 경고, 요구사항 끊김 */
class BizReview19Test {

    private static final String REPORT = "자료/서비스관리실 도착 평가 보고서.pdf";

    private static BlueprintDto bp() {
        return TaskPipelineServiceTest.bizBlueprint().withPlan(List.of(), List.of(new BlueprintDto.Doc(REPORT, "도착 평가 보고서")), List.of(REPORT), List.of());
    }

    private static String report(String date, String body) {
        return "문서 종류: 보고서\n회사명: 대성상사\n문서번호: 서비스-2026-0611\n작성일: " + date + "\n작성 부서: 서비스관리실\n\n" + body;
    }

    // ---- 1 날짜 검사 ----

    @Test
    @DisplayName("1: 지난 사건 문장과 기간 표현은 기한 줄이 아니다")
    void pastEventsAreNotDeadlines() {
        assertThat(DocDateFixService.isDeadlineText("2026-05-28 임태민 차장이 마감용 상태표에 반영.")).isFalse();
        assertThat(DocDateFixService.isDeadlineText("지급 마감 반영, 2026-08-31 윤지원 차장 지급 합계란 입력.")).isFalse();
        assertThat(DocDateFixService.isDeadlineText("2026-09-17 한지원 과장이 공공텃밭 마감 검토에서 구역별 검침 내역과 위탁 점검비를 구분함.")).isFalse();
        assertThat(DocDateFixService.isDeadlineText("2026-11-03 윤예린 팀장이 7월부터 10월까지 지급 현황란에 같은 서식 번호를 적음.")).isFalse();
        assertThat(DocDateFixService.isDeadlineText("7월부터 10월까지")).isFalse();
    }

    @Test
    @DisplayName("1: 진짜 기한 줄은 그대로 기한으로 본다")
    void realDeadlinesStay() {
        assertThat(DocDateFixService.isDeadlineText("제출 기한은 2026-09-30입니다.")).isTrue();
        assertThat(DocDateFixService.isDeadlineText("2026-09-30까지 제출해야 함.")).isTrue();
        assertThat(DocDateFixService.isDeadlineText("2026-09-30까지 보완 서류를 제출한다.")).isTrue();
        assertThat(DocDateFixService.isDeadlineText("기한")).isTrue();
        assertThat(DocDateFixService.isDeadlineText("마감일")).isTrue();
    }

    @Test
    @DisplayName("1: 사건 문장의 날짜가 있는 문서는 기한 오류가 아니라 작성일을 올려 코드가 맞춘다")
    void narratedEventsAlignTheDate() {
        String body = "## 1. 요약\n정시 배송률 범례는 2026-05-28 임태민 차장이 마감용 상태표에 반영.\n\n## 2. 현황\n표를 정리함.\n";
        var docs = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2026-05-20", body))));
        var before = BizDocDateGuardService.problemsByPath(bp(), docs);
        assertThat(before.values().stream().flatMap(List::stream)).noneMatch(p -> p.contains("앞선 기한"));
        assertThat(DocDateFixService.bounds(docs.getFirst().pages()).earliestDeadline()).isNull();
    }

    @Test
    @DisplayName("1: 표 행과 '담당자 / 날짜' 줄의 날짜도 한 일의 날짜로 보고 작성일을 올린다")
    void tableRowsAndAssigneeLinesCount() {
        String body = "## 1. 요약\n지급을 정리함.\n\n## 2. 대조 내역\n\n| 항목 | 담당 | 날짜 |\n|---|---|---|\n| 지급 마감 반영 | 윤지원 차장 | 2026-08-31 |\n\n## 3. 확인\n담당자 윤지원 차장 / 2026-09-01\n";
        var pages = List.of(report("2026-08-21", body));
        assertThat(DocDateFixService.latestNarrated(pages)).isEqualTo("2026-09-01");
        var docs = List.of(new BizDraftDto.DocDraft(REPORT, pages));
        assertThat(BizDocDateGuardService.check(bp(), docs).ok()).isFalse();
        var fixed = BizDocDateGuardService.aligned(bp(), docs);
        assertThat(BizDocDateGuardService.headDate(fixed.getFirst().pages())).isEqualTo("2026-09-01");
        assertThat(BizDocDateGuardService.check(bp(), fixed).ok()).isTrue();
    }

    @Test
    @DisplayName("1: 기한 칸과 앞날 행의 날짜는 사건일로 세지 않는다")
    void deadlineColumnIsNotNarrated() {
        String body = "## 2. 후속 조치\n\n| 항목 | 담당 | 기한 |\n|---|---|---|\n| 보완 서류 제출 | 박도현 | 2026-10-30 |\n";
        assertThat(DocDateFixService.latestNarrated(List.of(report("2026-10-09", body)))).isNull();
    }

    @Test
    @DisplayName("1: 실패 메시지에 걸린 줄 원문이 들어간다")
    void messageHasTheLine() {
        String body = "## 1. 요약\n제출 기한은 2026-05-28까지입니다.\n";
        var docs = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2026-06-02", body))));
        var r = BizDocDateGuardService.check(bp(), docs);
        assertThat(r.ok()).isFalse();
        assertThat(r.detail()).contains("걸린 줄").contains("제출 기한은 2026-05-28까지입니다.");
    }

    @Test
    @DisplayName("1: 같은 문서가 같은 이유로 두 번 연속 걸리면 두 번째부터 경고다")
    void repeatedDateFailureBecomesWarning() {
        String body = "## 1. 요약\n제출 기한은 2026-05-28까지입니다.\n";
        var docs = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2026-06-02", body))));
        Set<String> seen = new HashSet<>();
        var first = BizDocDateGuardService.check(bp(), docs, seen);
        assertThat(first.needsRegeneration()).isTrue();
        var second = BizDocDateGuardService.check(bp(), docs, seen);
        assertThat(second.ok()).isFalse();
        assertThat(second.needsRegeneration()).isFalse();
        assertThat(second.level()).isEqualTo(GenCheckResultDto.WARN);
        // 고쳐지면 기록이 지워지고, 다시 걸리면 처음처럼 실패다
        var fixed = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2026-05-20", body))));
        assertThat(BizDocDateGuardService.check(bp(), fixed, seen).ok()).isTrue();
        assertThat(BizDocDateGuardService.check(bp(), docs, seen).needsRegeneration()).isTrue();
    }

    @Test
    @DisplayName("6: 경고 검사(BizFairnessService)도 같은 기한 판정을 쓴다")
    void fairnessUsesTheSameDeadlineRule() {
        String body = "## 1. 요약\n2026-05-28 임태민 차장이 마감용 상태표에 반영.\n2026-04-01부터 2026-05-20까지 수치를 모음.\n";
        var docs = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2026-06-02", body))));
        assertThat(BizFairnessService.deadlineHits(docs)).isEmpty();
        var real = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2026-06-02", "## 1. 요약\n제출 기한은 2026-05-28입니다.\n"))));
        assertThat(BizFairnessService.deadlineHits(real)).hasSize(1);
    }

    // ---- 2 모양 한도 ----

    private static String tablePage(int dataRows, String factRow) {
        StringBuilder sb = new StringBuilder("## 1. 요약\n표로 정리함.\n\n## 2. 현황\n\n| 항목 | 담당 | 날짜 |\n|---|---|---|\n");
        for (int i = 1; i <= dataRows; i++) sb.append("| 항목").append(i).append(" | 박도현 | 2026-05-").append(String.format("%02d", i)).append(" |\n");
        if (factRow != null) sb.append(factRow).append('\n');
        sb.append("\n## 3. 검토·분석\n대조함.\n\n## 4. 건의\n진행함.\n");
        return sb.toString();
    }

    private static int rows(List<String> pages) {
        int n = 0;
        for (String p : pages) for (String l : p.split("\n")) if (l.strip().startsWith("|") && !l.contains("---")) n++;
        return n;
    }

    @Test
    @DisplayName("2: 표 21줄은 코드가 줄이고, 사실 문장이 든 행은 지킨다")
    void tableRowsAreTrimmed() {
        String fact = "정시율 점검은 재방문 점검으로 이어짐";
        List<String> pages = List.of(report("2026-06-02", tablePage(20, "| " + fact + " | 박도현 | 2026-05-30 |")));
        assertThat(rows(pages)).isEqualTo(22);
        List<String> out = DocShapeFixService.trimmedRows(pages, List.of(fact));
        assertThat(rows(out)).isEqualTo(DocKindService.MAX_TABLE_ROWS);
        assertThat(String.join("\n", out)).contains(fact).contains("| 항목 | 담당 | 날짜 |").contains("항목1 ");
        // 줄이기는 끝쪽 행부터
        assertThat(String.join("\n", out)).doesNotContain("항목20 ");
        // 바뀔 것이 없으면 같은 목록
        assertThat(DocShapeFixService.trimmedRows(out, List.of(fact))).isSameAs(out);
    }

    @Test
    @DisplayName("2: 사실 행만으로 20줄을 못 맞추면 있는 만큼만 줄인다")
    void factRowsAreKept() {
        StringBuilder sb = new StringBuilder("## 2. 현황\n\n| 항목 | 값 |\n|---|---|\n");
        List<String> facts = new java.util.ArrayList<>();
        for (int i = 0; i < 22; i++) {
            String f = "사실 문장 번호 " + i + "은 기록에 있음";
            facts.add(f);
            sb.append("| ").append(f).append(" | 1 |\n");
        }
        List<String> out = DocShapeFixService.trimmedRows(List.of(sb.toString()), facts);
        assertThat(out).isEqualTo(List.of(sb.toString()));
    }

    @Test
    @DisplayName("2: 표 줄이 상한을 20% 이내로 넘으면 경고, 넘으면 실패이고 이름이 구조와 문체로 나뉜다")
    void layoutWarnsWithinTwentyPercent() {
        // 머리줄 포함 22줄(상한 20의 110%)
        var over = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2026-06-02", tablePage(21, null)))));
        var checks = BizCheckService.shapeChecks(over, p -> "보고서");
        assertThat(checks).extracting(GenCheckResultDto::name).containsExactly(BizCheckService.SHAPE_LAYOUT, BizCheckService.SHAPE_STYLE);
        assertThat(checks.getFirst().ok()).isFalse();
        assertThat(checks.getFirst().needsRegeneration()).isFalse();
        assertThat(checks.getFirst().level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(checks.get(1).ok()).isTrue();
        // 머리줄 포함 26줄(130%)
        var way = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2026-06-02", tablePage(25, null)))));
        assertThat(BizCheckService.shapeChecks(way, p -> "보고서").getFirst().needsRegeneration()).isTrue();
        // 모양 문제가 없으면 둘 다 통과
        var fine = List.of(new BizDraftDto.DocDraft(REPORT, List.of(report("2026-06-02", tablePage(5, null)))));
        assertThat(BizCheckService.shapeChecks(fine, p -> "보고서")).allMatch(GenCheckResultDto::ok);
    }

    @Test
    @DisplayName("2: 기록 표만 든 소제목은 빈 소제목이 아니다")
    void headingWithOnlyRecordTableIsNotEmpty() {
        String page = report("2026-06-02", "## 1. 요약\n정리함.\n\n## 2. 현황\n표를 봄.\n\n## 3. 검토·분석\n대조함.\n\n## 4. 건의\n진행함.\n");
        var withRecord = BizRecordTableService.appended(REPORT, List.of(page));
        // 기록 표를 붙였는데도 마지막 소제목 아래가 비어 보이지 않아야 한다
        var emptyLast = List.of(report("2026-06-02", "## 1. 요약\n정리함.\n\n## 2. 현황\n표를 봄.\n\n## 3. 검토·분석\n대조함.\n\n## 4. 건의\n"));
        var recorded = BizRecordTableService.appended(REPORT, emptyLast);
        var checks = BizCheckService.shapeChecks(List.of(new BizDraftDto.DocDraft(REPORT, recorded)), p -> "보고서");
        assertThat(withRecord).isNotEmpty();
        assertThat(checks.getFirst().detail()).doesNotContain("소제목 아래 본문이 없습니다: 4");
    }

    // ---- 3, 5 필러와 재시도 예산 ----

    @Test
    @DisplayName("3: 날짜, 문서 구조, 필러 실패만 남았으면 설계도 재시작 없이 멈추는 종류다")
    void softFailuresDoNotRestartTheBlueprint() {
        var date = new GenCheckResultDto(BizDocDateGuardService.CHECK, false, "x");
        var layout = new GenCheckResultDto(BizCheckService.SHAPE_LAYOUT, false, "x");
        var filler = new GenCheckResultDto(BizCheckService.SHAPE_LAYOUT + BizPipelineService.FILLER_SUFFIX, false, "x");
        var other = new GenCheckResultDto("정답 키 점검", false, "x");
        assertThat(RegenBudgetService.softOnly(List.of(date, layout, filler))).isTrue();
        assertThat(RegenBudgetService.softOnly(List.of(date, other))).isFalse();
        assertThat(RegenBudgetService.softOnly(List.of())).isFalse();
    }

    @Test
    @DisplayName("3: 필러 요청 글자 수는 종류별 상한의 90% 이하다")
    void fillerRequestStaysUnderNinetyPercent() {
        BlueprintDto b = TaskPipelineServiceTest.bizBlueprint().withPlan(List.of(), List.of(new BlueprintDto.Doc(REPORT, "도착 평가 보고서")), List.of(REPORT), List.of());
        DocKindService.Limit limit = DocKindService.limitOf(FillerService.kindOf(b, REPORT));
        if (limit == null) return;
        assertThat(FillerService.requestChars(b, REPORT, limit.chars())).isLessThanOrEqualTo((int) (limit.chars() * 0.9));
    }

    // ---- 7 모델, 8 프롬프트 ----

    @Test
    @DisplayName("8: 끊긴 요구사항 줄(연결어미로 끝남)은 경고로 잡고 온전한 줄은 통과시킨다")
    void danglingRequirementIsWarned() {
        var bad = BizFairnessService.requirementEnds(List.of("1. 자료를 읽는다.", "3. 계산 근거를 표의 숫자와 일치시키고"));
        assertThat(bad.ok()).isFalse();
        assertThat(bad.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(BizFairnessService.requirementEnds(List.of("1. 자료를 읽는다.", "2. 월보 제출 보고를 확인한다.")).ok()).isTrue();
    }

    @Test
    @DisplayName("8: 정답 키 점검 프롬프트가 초과, 이상, 미만, 이하 방향이 자료에 있는지 본다")
    void answerKeyPromptChecksDirection() throws Exception {
        try (var in = getClass().getResourceAsStream("/taskgen/review/answer-key.md")) {
            assertThat(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).contains("초과, 이상, 미만, 이하");
        }
    }
}
