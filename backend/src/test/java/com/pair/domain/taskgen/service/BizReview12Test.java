package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.BizBlueprintDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.ReviewResultDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 12차 검토(2026-12-05) 반영: 보고서 부록의 실제 문장과 표 사례를 고정 입력으로 */
class BizReview12Test {

    private static final ObjectMapper JSON = new ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    @DisplayName("421, 422, 423, 425 필요한 문서: '~작성함, ~계획, ~일정으로 둠, ~제안함, ~올렸습니다, ~대조 항목' 끝말 나열이 걸린다")
    void newListEndings() {
        String text = "정다은 주임이 협력실 대조서를 작성함.\n"
                + "품질지원실은 다음 달 상담 기록을 정리할 계획.\n"
                + "현장 의견은 검토 일정으로 둠.\n"
                + "오다은 주임이 보강 일정을 제안함.\n"
                + "접수 창구별 기록을 표로 나눠 올렸습니다.\n"
                + "품목별 구입비와 전자증빙 매수는 대조 항목이다.\n"
                + "2026-10-08 승인 합계 780000원을 대조했고 12건을 확인했다.\n";
        assertThat(TaskWritingService.circularHits(text)).hasSizeGreaterThanOrEqualTo(6).noneMatch(s -> s.contains("12건"));
    }

    @Test
    @DisplayName("표 상태 칸이 동작 이름뿐인 행(plain 으로 '이름 대조')과 같은 날짜가 8번 넘는 줄도 나열로 센다")
    void actionOnlyRowsAndRepeatedDate() {
        StringBuilder sb = new StringBuilder();
        for (String item : List.of("신청월 대조", "품목 확인", "구입비 검토", "증빙 매수 편입")) sb.append("협력실 ").append(item).append('\n');
        sb.append("사실 문장으로 8월 지급액은 126000원이다.\n");
        assertThat(TaskWritingService.circularHits(sb.toString())).hasSize(4);

        // 숫자는 날짜뿐인 문장이어야 센다
        StringBuilder only = new StringBuilder();
        for (String w : List.of("가", "나", "다", "라", "마", "바", "사", "아", "자")) only.append("2026-10-15 협력실 ").append(w).append(" 항목을 처리했다.\n");
        assertThat(TaskWritingService.circularHits(only.toString())).hasSize(9);
    }

    @Test
    @DisplayName("필요한 문서 나열 비율이 25%를 넘으면 실패 대상이고, 설계도 사실 문장은 세지 않는다")
    void neededListFails() {
        String text = "정다은 주임이 협력실 대조서를 작성함.\n현장 의견은 검토 일정으로 둠.\n오다은 주임이 보강 일정을 제안함.\n"
                + "8월 지급액은 126000원으로 마감했다.\n9월 신청액은 138000원으로 집계했다.\n예산 잔액은 12000원이었다.\n한도는 100000원이다.\n";
        assertThat(TaskWritingService.neededListHits(text, s -> false)).hasSize(3);
        assertThat(TaskWritingService.neededListHits(text, s -> s.contains("작성함") || s.contains("제안함"))).isEmpty();
        String fine = "8월 지급액은 126000원으로 마감했다.\n9월 신청액은 138000원으로 집계했다.\n예산 잔액은 12000원이었다.\n한도는 100000원이다.\n현장 의견은 검토 일정으로 둠.\n";
        assertThat(TaskWritingService.neededListHits(fine, s -> false)).isEmpty();
        assertThat(StageRouteService.markedStages("")).isEmpty();
        assertThat(new GenCheckResultDto(TaskWritingService.NEEDED_LIST_CHECK, false, "x").needsRegeneration()).isTrue();
    }

    @Test
    @DisplayName("423, 426 요구사항: 일반 문구가 번호 없이 끼어도 1부터 다시 매기고, '혼동하기 쉬운' 문구도 일반 문구로 바뀐다")
    void requirementsRenumbered() {
        List<String> out = TaskWritingService.plainRequirements(List.of(
                "1. 필요한 자료를 골라 읽으세요.",
                "2. 함정이 되는 규칙을 자료의 기준대로 반영하세요.",
                "3. 근거를 제시하세요.",
                "4. 결론을 정하세요."));
        assertThat(out).containsExactly("1. 필요한 자료를 골라 읽으세요.", "2. " + TaskWritingService.PLAIN_REQUIREMENT, "3. 근거를 제시하세요.", "4. 결론을 정하세요.");
        List<String> lost = TaskWritingService.plainRequirements(List.of(
                "1. 필요한 자료를 골라 읽으세요.",
                "2. 혼동하기 쉬운 계산을 자료의 기준에 맞게 수행하고 정리하세요.",
                "3. 함정이 되는 규칙을 반영하세요.",
                "4. 근거를 제시하세요."));
        assertThat(lost).containsExactly("1. 필요한 자료를 골라 읽으세요.", "2. " + TaskWritingService.PLAIN_REQUIREMENT, "3. 근거를 제시하세요.");
    }

    @Test
    @DisplayName("423 접수지원실: 작성일 10-22인데 건의 표 계획 행이 10-14~10-20이면 그 행들만 작성일 다음 평일 뒤로 밀린다")
    void planRowsShift() {
        var pages = List.of("작성일: 2026-10-22\n\n## 건의\n\n| 건의 | 일자 |\n| --- | --- |\n"
                + "| 기간 선택 항목 검토 일정으로 둠 | 2026-10-14 |\n| 보완 자료 제출 계획 | 2026-10-20 |\n\n"
                + "## 현황\n\n| 항목 | 일자 | 상태 |\n| --- | --- | --- |\n| 접수 대조 | 2026-10-12 | 대조 완료 |\n");
        List<String> out = DocDateFixService.shiftPlanRows(pages, "2026-10-22");
        assertThat(out.getFirst()).contains("| 2026-10-23 |").contains("| 2026-10-29 |").contains("| 2026-10-12 |").doesNotContain("2026-10-14").doesNotContain("2026-10-20");
        assertThat(DocDateFixService.shiftDeadlines(pages, "2026-10-22").getFirst()).contains("| 2026-10-23 |");
        var fine = List.of("작성일: 2026-10-01\n\n| 건의 | 일자 |\n| --- | --- |\n| 보완 일정으로 둠 | 2026-10-05 |\n");
        assertThat(DocDateFixService.shiftPlanRows(fine, "2026-10-01")).isSameAs(fine);
    }

    @Test
    @DisplayName("421 운송비 대조서: 작성일 11-20인데 조치 기한이 2027-03-02~05이면 작성일 다음 평일부터 같은 간격으로 당긴다")
    void farDatesPulled() {
        var pages = List.of("작성일: 2026-11-20\n\n## 조치\n\n| 조치 | 기한 |\n| --- | --- |\n| 운송비 보완 | 2027-03-02 |\n| 증빙 보완 | 2027-03-05 |\n\n2026-11-10 대조를 마쳤다.\n");
        List<String> out = DocDateFixService.pullFarDates(pages, "2026-11-20");
        assertThat(out.getFirst()).contains("| 2026-11-23 |").contains("| 2026-11-26 |").contains("2026-11-10").contains("작성일: 2026-11-20").doesNotContain("2027");
        var near = List.of("작성일: 2026-11-20\n\n2026-12-15 제출한다.\n");
        assertThat(DocDateFixService.pullFarDates(near, "2026-11-20")).isSameAs(near);
    }

    @Test
    @DisplayName("422 성장지원실 8월 보고서: '08-31까지 접수된', '09-11까지 반영한' 과거 사건은 기한이 아니라 작성일 하한이다")
    void pastParticipleBeforeUntil() {
        var pages = List.of("작성일: 2026-08-28\n\n## 현황\n\n2026-08-31까지 접수된 20건을 확인했다.\n2026-09-11까지 반영한 이수율은 80%이다.\n");
        assertThat(DocDateFixService.bounds(pages).earliestDeadline()).isNull();
        assertThat(DocDateFixService.bounds(pages).latestPastEvent()).isEqualTo("2026-09-11");
        assertThat(DocDateFixService.reconcile("2026-08-28", pages)).isEqualTo("2026-09-11");
    }

    @Test
    @DisplayName("426: AI 단독 풀이의 함정 문항은 숨은 결함 caughtBy 만 쓴다(모든 단답형을 함정으로 세지 않는다)")
    void soloTrapQuestionsFromCaughtBy() {
        var d = BizFixtures.good("biz-solo");
        var flaw = new DevDraftDto.HiddenFlaw("함정", "자료 대조", "Q1");
        var edited = BizFixtures.edit(d, b -> b.hiddenFlaws(List.of(flaw)));
        assertThat(BizSoloSolveService.trapQuestions(edited)).containsExactly(0);
        var legacy = BizFixtures.edit(d, b -> b.hiddenFlaws(List.of(new DevDraftDto.HiddenFlaw("함정", "자료 대조", "자료 대조"))));
        assertThat(BizSoloSolveService.trapQuestions(legacy)).containsExactly(2, 3);
    }

    @Test
    @DisplayName("424 B9: CSV 한 열의 값이 첫 완료, 취소, 중복, 재처리로 포함과 제외를 나누면 걸리고, 합계 열만 있으면 통과")
    void b9ColumnValues() throws Exception {
        var b = BlueprintService.normalized(JSON.readValue(TaskPromptService.BIZ_EXAMPLE, BizBlueprintDto.class).toBlueprint(), true);
        var split = new BlueprintDto.Table("자료/상담 기록.csv", List.of("권역", "처리 기록", "건수"),
                List.of(List.of("동부권", "첫 완료", "52"), List.of("동부권", "취소", "5"), List.of("동부권", "중복", "4"), List.of("동부권", "재처리", "3")));
        var plain = new BlueprintDto.Table("자료/상담 기록.csv", List.of("권역", "상담 건수"), List.of(List.of("동부권", "64")));
        var flaw = new BlueprintDto.Flaw("B9 실적 정의", "자료", b.flaws().getFirst().evidence(), "Q1", "64", null);
        assertThat(BizBlueprintService.b9ValueProblems(withTables(b, List.of(flaw), List.of(split)))).singleElement().asString().contains("처리 기록");
        assertThat(BizBlueprintService.b9ValueProblems(withTables(b, List.of(flaw), List.of(plain)))).isEmpty();
        var other = new BlueprintDto.Flaw("B7 경계", "자료", b.flaws().getFirst().evidence(), "Q1", "64", null);
        assertThat(BizBlueprintService.b9ValueProblems(withTables(b, List.of(other), List.of(split)))).isEmpty();
    }

    @Test
    @DisplayName("426: 60분 과제의 함정이 1개이면 설계도 품질에서 걸리고 40분은 걸리지 않는다")
    void sixtyMinutesNeedTwoTraps() throws Exception {
        var b = BlueprintService.normalized(JSON.readValue(TaskPromptService.BIZ_EXAMPLE, BizBlueprintDto.class).toBlueprint(), true);
        var one = withTables(b, List.of(b.flaws().getFirst()), b.tables());
        assertThat(BizBlueprintService.qualityProblems(one, 60, "")).anyMatch(p -> p.contains("함정이 2개 이상"));
        assertThat(BizBlueprintService.qualityProblems(one, 40, "")).noneMatch(p -> p.contains("함정이 2개 이상"));
    }

    @Test
    @DisplayName("425 Q3: 보기 84000 = 단가 1500 x (열 합계 70 - 한 행 값 14)는 근거가 있어 오탐이 아니다")
    void choiceOriginSumMinusCell() {
        var trap = new BizDraftDto.Trap("제외", "근거 근거 근거 근거", "105,000원", "120,000원");
        var q = new BizDraftDto.QuestionDraft(BizDraftDto.Type.SINGLE, "신청비는?", List.of(new BizDraftDto.Choice("105,000원", true), new BizDraftDto.Choice("120,000원", false),
                new BizDraftDto.Choice("84,000원", false), new BizDraftDto.Choice("93,500원", false)), List.of(), "", List.of(), List.of());
        var csv = new DevDraftDto.FileDraft("자료/모임.csv", "모임,예정인원\n온유,14\n다솜,18\n모아,10\n해봄,16\n한결,12\n");
        var docs = List.of(new BizDraftDto.DocDraft("자료/문서.pdf", List.of("1인당 단가는 1,500원이다.")));
        var d = new BizDraftDto("t", "s", "c", "k", List.of(), List.of(), List.of("a", "b", "c"), docs, List.of(csv), "", trap, List.of(q), null, null, null, null, null);
        var r = BizPairService.choiceOrigin(d, new BizTableService(d.csvFiles()));
        assertThat(r.detail()).contains("93,500원").doesNotContain("84,000원");
    }

    @Test
    @DisplayName("424 C2: 검수 모델이 '수정 불필요'라고 쓴 지적은 위반으로 세지 않는다")
    void consistencySelfDenied() {
        var v = new ReviewResultDto.Violation("C2", "q", "자료", "현재는 일치하므로 수정 불필요할 수 있습니다", "WRITING");
        assertThat(TaskReviewService.selfDenied(v)).isTrue();
        var real = new ReviewResultDto.Violation("C2", "q", "자료", "예산을 1080000으로 고쳐라", "WRITING");
        assertThat(TaskReviewService.selfDenied(real)).isFalse();
    }

    private static BlueprintDto withTables(BlueprintDto b, List<BlueprintDto.Flaw> flaws, List<BlueprintDto.Table> tables) {
        return new BlueprintDto(b.title(), b.summary(), b.code(), b.category(), b.competencies(), b.scenario(), b.api(), b.facts(), b.examples(), flaws,
                b.judgments(), b.trapKeywords(), b.conclusion(), tables, b.figures(), b.docs(), b.questionPlan(), b.cases(), b.neededFiles(), b.fillers());
    }
}
