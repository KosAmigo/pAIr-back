package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.ReviewResultDto;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 13차 검토(2026-12-05) 반영: 보고서 부록의 실제 문장과 표 사례를 고정 입력으로 */
class BizReview13Test {

    private static final ObjectMapper JSON = new ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static String tableRows(String header, String sep, List<String> rows) {
        return header + "\n" + sep + "\n" + String.join("\n", rows) + "\n";
    }

    @Test
    @DisplayName("1: 표 한 행을 한 문장으로 센다. 결정 표 나열 행이 많으면 문장 줄글이 사실뿐이어도 걸린다")
    void tableRowsCounted() {
        String facts = "8월 지급액은 126000원으로 마감했다.\n9월 신청액은 138000원으로 집계했다.\n예산 잔액은 12000원이었다.\n한도는 100000원이다.\n";
        String table = tableRows("| 결정 | 담당 | 기한 |", "| --- | --- | --- |", List.of(
                "| 기간 선택 항목은 검토에 반영함 | 정다은 주임 | 2026-10-13 |",
                "| 현장 의견은 살피는 절차로 진행함 | 오다은 주임 | 2026-10-14 |",
                "| 보완 자료는 초안 작성 | 한수진 대리 | 2026-10-15 |",
                "| 접수 창구 기록은 논의함 | 박하늘 사원 | 2026-10-16 |"));
        // 문장 4개(사실) + 표 4행(나열) = 50%
        assertThat(TaskWritingService.neededListHits(facts + "\n" + table, s -> false)).hasSize(4);
        // 표를 빼면 사실뿐이라 걸리지 않는다
        assertThat(TaskWritingService.neededListHits(facts, s -> false)).isEmpty();
        // 머리글 행과 구분 행은 세지 않는다
        assertThat(TaskWritingService.neededListHits(table, s -> false)).hasSize(4);
    }

    @Test
    @DisplayName("1: 표 행에 금액이 있으면 나열이 아니고, 나열 비율이 정확히 25%이면 실패 대상이다")
    void tableFactRowAndExactBoundary() {
        String facts = "8월 지급액은 126000원으로 마감했다.\n9월 신청액은 138000원으로 집계했다.\n예산 잔액은 12000원이었다.\n";
        String fact = "| 8월 정산액 확인은 검토에 반영함 | 126000원 | 정다은 주임 |";
        assertThat(TaskWritingService.neededListHits(tableRows("| 결정 | 금액 | 담당 |", "| --- | --- | --- |", List.of(fact, fact, fact)), s -> false)).isEmpty();
        // 문장 9개 + 나열 3개 = 12개 중 3개 = 25.0%
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) sb.append(facts);
        String text = sb + "현장 의견은 검토에 반영함.\n보완 자료는 초안 작성.\n접수 기록은 논의함.\n";
        assertThat(TaskWritingService.neededListHits(text, s -> false)).hasSize(3);
    }

    @Test
    @DisplayName("1: 보고서에 적힌 끝말(반영함, 살피는 절차로 진행함, 논의함, 의견 작성, 초안 작성, 제안했습니다, 검토했습니다)이 나열로 걸린다")
    void reportEndings() {
        String text = "현장 의견은 검토에 반영함.\n접수 기록은 살피는 절차로 진행함.\n보완 항목은 논의함.\n담당 부서 의견 작성.\n정리 방식은 초안 작성.\n"
                + "품질지원실이 보강 방식을 제안했습니다.\n협력실이 접수 항목을 검토했습니다.\n2026-10-08 승인 합계 780000원을 대조했고 12건을 확인했다.\n";
        assertThat(TaskWritingService.circularHits(text)).hasSize(7).noneMatch(s -> s.contains("12건"));
    }

    @Test
    @DisplayName("2: 건의 표 행이 '~의견 작성'으로 끝나도 기한 칸 날짜가 작성일 이하이면 계획 행으로 보고 작성일 다음 평일 뒤로 민다")
    void planRowWithoutPlanEnding() {
        var pages = List.of("작성일: 2026-10-12\n\n## 건의\n\n| 건의 | 기한 |\n| --- | --- |\n"
                + "| 정책실 월보 항목 의견 작성 | 2026-10-02 |\n| 지점별 점검표 초안 제출 | 2026-10-08 |\n\n"
                + "## 현황\n\n| 항목 | 기한 | 상태 |\n| --- | --- | --- |\n| 접수 대조 | 2026-10-05 | 대조 완료 |\n");
        List<String> out = DocDateFixService.shiftPlanRows(pages, "2026-10-12");
        assertThat(out.getFirst()).contains("| 2026-10-13 |").contains("| 2026-10-19 |").contains("| 2026-10-05 |").doesNotContain("2026-10-02").doesNotContain("2026-10-08");
    }

    @Test
    @DisplayName("2: 같은 행의 다른 칸에 '완료'가 있어도 상태 칸이 아니면 끝난 일이 아니다. 과거형 완료 표시가 있으면 계획이 아니다")
    void finishedOnlyInStatusCell() {
        var pages = List.of("작성일: 2026-10-08\n\n| 조치 | 기한 | 상태 |\n| --- | --- | --- |\n| 결재 완료 내용으로 검토에 반영함 | 2026-10-01 | 진행 중 |\n");
        assertThat(DocDateFixService.shiftPlanRows(pages, "2026-10-08").getFirst()).contains("| 2026-10-09 |");
        var done = List.of("작성일: 2026-10-08\n\n| 조치 | 기한 |\n| --- | --- |\n| 대조를 마쳤고 입금함 | 2026-10-01 |\n");
        assertThat(DocDateFixService.shiftPlanRows(done, "2026-10-08")).isSameAs(done);
    }

    @Test
    @DisplayName("2: 작성일 10-08인데 기한이 2026-01-14(120일 넘게 앞)이거나 작성일 12-06인데 2027-01-03(다른 연도)이면 작성일 다음 평일부터 같은 간격으로 옮긴다")
    void strayDates() {
        var before = List.of("작성일: 2026-10-08\n\n| 조치 | 기한 |\n| --- | --- |\n| 계량 보완 | 2026-01-14 |\n| 증빙 보완 | 2026-01-15 |\n| 월간 점검 | 2026-10-20 |\n");
        List<String> out = DocDateFixService.pullStrayDates(before, "2026-10-08");
        assertThat(out.getFirst()).contains("| 2026-10-09 |").contains("| 2026-10-10 |").contains("| 2026-10-20 |").doesNotContain("2026-01");
        var year = List.of("작성일: 2026-12-06\n\n| 조치 | 기한 |\n| --- | --- |\n| 현장 보고 | 2027-01-03 |\n| 후속 보고 | 2027-01-04 |\n");
        assertThat(DocDateFixService.pullStrayDates(year, "2026-12-06").getFirst()).doesNotContain("2027").contains("| 2026-12-07 |");
        var fine = List.of("작성일: 2026-10-08\n\n| 조치 | 기한 |\n| --- | --- |\n| 점검 | 2026-10-20 |\n");
        assertThat(DocDateFixService.pullStrayDates(fine, "2026-10-08")).isSameAs(fine);
    }

    @Test
    @DisplayName("3: 필러 목표는 처음부터 넉넉하고(2.15배), 덧붙이기 한도는 20%, 필요한 묶음 계획 하한은 한도의 50%")
    void lengthTargets() {
        assertThat(MaterialGateService.FILLER_TARGET_RATIO).isGreaterThanOrEqualTo(2.0);
        assertThat(BizLengthService.SHORT_FIX_RATIO).isEqualTo(0.20);
        assertThat(BizLengthService.NEEDED_PLAN_MIN_RATIO).isGreaterThanOrEqualTo(0.50);
    }

    @Test
    @DisplayName("4: 빈 소제목, 첫 칸이 빈 표 행, 이어지는 표의 되풀이 머리줄을 지운다")
    void tidyBlanks() {
        var pages = List.of("작성일: 2026-10-12\n\n## 1. 요약\n\n## 2. 현황\n\n8월 취소율은 25.0퍼센트이다.\n\n| 조치 | 담당 |\n| --- | --- |\n| 안내판 보강 | 정다은 |\n",
                "| 조치 | 담당 |\n| --- | --- |\n|  | 관리실 임수진 팀장 |\n| 문자 채널 개설 | 오다은 |\n");
        List<String> out = DocShapeFixService.tidyBlanks(pages);
        String all = String.join("\n", out);
        assertThat(all).doesNotContain("## 1. 요약").contains("## 2. 현황").doesNotContain("관리실 임수진 팀장").contains("안내판 보강").contains("문자 채널 개설");
        assertThat(all.split("\\| 조치 \\| 담당 \\|", -1)).hasSize(2); // 머리줄은 한 번만
        assertThat(out.getFirst()).startsWith("작성일: 2026-10-12");
        var fine = List.of("작성일: 2026-10-12\n\n## 1. 요약\n\n내용이 있다.\n");
        assertThat(DocShapeFixService.tidyBlanks(fine)).isSameAs(fine);
    }

    @Test
    @DisplayName("4: 파일 이름에 부서가 있는 문서는 부서가 5개를 넘어도 작성 부서가 파일 이름 부서다")
    void deptsBeyondFiveKept() {
        List<String[]> docs = new java.util.ArrayList<>();
        for (String d : List.of("정책실", "협력실", "유통실", "보존실", "조달실", "품질관리실", "방문팀")) docs.add(new String[] {"자료/" + d + " 점검 보고서.pdf", ""});
        var cast = CompanyRosterService.cast("가나상사", docs);
        assertThat(cast.depts()).contains("보존실", "조달실", "품질관리실", "방문팀");
        assertThat(cast.want("자료/방문팀 점검 보고서.pdf")).isEqualTo("방문팀");
        assertThat(CompanyRosterService.authorOf(cast, "자료/조달실 점검 보고서.pdf").dept()).isEqualTo("조달실");
    }

    @Test
    @DisplayName("5: B10 근거 문장이 CSV 값 이름을 '~에서 옮겼다'처럼 규칙으로 말하면 걸리고, 비함정 문항이 함정 문항에 없는 자료원 이름을 쓰면 걸린다")
    void b10Names() throws Exception {
        var b = BlueprintService.normalized(JSON.readValue(TaskPromptService.BIZ_EXAMPLE, BizBlueprintDto.class).toBlueprint(), true);
        var table = new BlueprintDto.Table("자료/운영 기록.csv", List.of("강좌", "자료원", "인원"), List.of(List.of("수채입문", "현장 출입", "17"), List.of("손뜨개", "접수 명단", "20")));
        var bad = new BlueprintDto.Flaw("B10 지난 값 대조", "자료", "박서윤 담당자는 8월 보고의 참여자 실적을 현장출입 값에서 옮겼다고 설명함", "Q2", "64", null);
        var ok = new BlueprintDto.Flaw("B10 지난 값 대조", "자료", "박서윤 담당자는 8월 보고의 참여자 실적 칸이 37명이라고 설명함", "Q2", "64", null);
        var trapCase = new BlueprintDto.Case("Q2", "s", "66", "근거", "운영 보고에 기재할 9월 참여자 수는?", List.of(), false);
        var plainCase = new BlueprintDto.Case("Q1", "s", "3", "근거", "접수 자료원에 기재된 준비 시간은 몇 시간 초과입니까?", List.of(), false);
        var withCases = new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), List.of(bad),
                b.judgments(), b.trapKeywords(), b.conclusion(), List.of(table), b.figures(), b.docs(), b.questionPlan(), List.of(plainCase, trapCase), b.neededFiles(), b.fillers());
        assertThat(BizBlueprintService.b10NameProblems(withCases)).anyMatch(p -> p.contains("값 이름")).anyMatch(p -> p.contains("접수 자료원"));
        var fine = new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), List.of(ok),
                b.judgments(), b.trapKeywords(), b.conclusion(), List.of(table), b.figures(), b.docs(), b.questionPlan(),
                List.of(new BlueprintDto.Case("Q1", "s", "3", "근거", "준비 작업 편성표에 적힌 준비 시간은 몇 시간 초과입니까?", List.of(), false), trapCase), b.neededFiles(), b.fillers());
        assertThat(BizBlueprintService.b10NameProblems(fine)).isEmpty();
    }

    @Test
    @DisplayName("6: 일관성 점검 C2가 함정 근거 문장을 CSV와 맞추라고 지적하면 버리고, 다른 지적은 남긴다")
    void consistencyDropsFlawEvidence() throws Exception {
        var b = BlueprintService.normalized(JSON.readValue(TaskPromptService.BIZ_EXAMPLE, BizBlueprintDto.class).toBlueprint(), true);
        var flaw = new BlueprintDto.Flaw("B10 지난 값 대조", "자료", "정책실 월보는 8월 전체 취소율을 25.0퍼센트로 마감함", "Q1", "64", null);
        var bp = new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), List.of(flaw),
                b.judgments(), b.trapKeywords(), b.conclusion(), b.tables(), b.figures(), b.docs(), b.questionPlan(), b.cases(), b.neededFiles(), b.fillers());
        var onEvidence = new ReviewResultDto.Violation("C2", "정책실 월보는 8월 전체 취소율을 25.0퍼센트로 마감함", "정책실 월보.pdf", "CSV 값에 맞춰 30퍼센트로 고쳐라", "WRITING");
        var other = new ReviewResultDto.Violation("C2", "예산은 270000원이다", "회의록.pdf", "예산을 CSV와 맞춰라", "WRITING");
        assertThat(TaskReviewService.withoutFlawEvidence(List.of(onEvidence, other), bp)).containsExactly(other);
    }

    @Test
    @DisplayName("7: 객관식 보기에 함정에 빠진 답(defaultAnswer)이 있는 문항도 함정 문항이라 보고 기준 단서 검사를 건다")
    void choiceWithTrapValueIsCaught() throws Exception {
        var b = BlueprintService.normalized(JSON.readValue(TaskPromptService.BIZ_EXAMPLE, BizBlueprintDto.class).toBlueprint(), true);
        var flaw = new BlueprintDto.Flaw("B11 버림", "자료", "평가실 보고서는 전체 참여율을 83.6퍼센트로 적음", "Q4", "135000", null);
        var q1 = new BlueprintDto.Case("Q1", "s", "2곳", "근거", "이번 분기 요건을 충족하는 기관은 몇 곳입니까?", List.of("1곳", "2곳", "3곳", "135000"), false);
        var q4 = new BlueprintDto.Case("Q4", "s", "54000", "근거", "심사표에 기재되는 지원금은?", List.of(), false);
        var q3 = new BlueprintDto.Case("Q3", "s", "11명", "근거", "대기자 수는?", List.of("9명", "11명", "13명"), false);
        var bp = new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), List.of(flaw),
                b.judgments(), b.trapKeywords(), b.conclusion(), b.tables(), b.figures(), b.docs(), b.questionPlan(), List.of(q1, q3, q4), b.neededFiles(), b.fillers());
        assertThat(BizFairnessService.caughtIds(bp)).containsExactlyInAnyOrder("Q4", "Q1");
    }
}
