package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.global.config.TaskGenProperties;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 10차 검토(2026-12-05) 반영: 10차 과제 문장을 고정 입력으로 */
class BizReview10Test {

    @Test
    @DisplayName("380: '운영기간 기준 270일' 같은 일수 값은 문서 값이고, 'N월 N일' 날짜는 값이 아니다")
    void dayCountIsValueButDateIsNot() {
        assertThat(BizBlueprintService.valueNumbers("재정실 공문은 운영기간 기준 270일 초과를 충족으로 정함")).contains("270");
        assertThat(BizBlueprintService.valueNumbers("심사실은 4월 10일에 회의를 열었다")).isEmpty();
        assertThat(BizBlueprintService.valueNumbers("2026-04-10 회의, 12월 4일 접수, 3쪽, 2차 심사")).isEmpty();
        assertThat(BizBlueprintService.criterionValues("운영기간 기준 270일 이상")).contains("270");
    }

    private static RegenBudgetService budget() {
        TaskGenProperties props = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, 2);
        return new RegenBudgetService(props, 1.0, 1.0, "BATCH");
    }

    @Test
    @DisplayName("380: 설계도 형식이 같은 사례(Q1)에서 기준 180일, 270일로 설명 숫자만 바뀌며 반복되면 같은 실패로 멈춘다")
    void sameCaseSameFailureStops() {
        var b = budget();
        String name = "설계도 형식";
        assertThat(b.sameFailureAgain(List.of(new GenCheckResultDto(name, false, "사례 Q1 의 근거 문장에 문서에만 있는 값(기준 180일)이 없습니다")))).isFalse();
        assertThat(b.sameFailureAgain(List.of(new GenCheckResultDto(name, false, "사례 Q1 의 근거 문장에 문서에만 있는 값(기준 270일)이 없습니다")))).isTrue();
    }

    @Test
    @DisplayName("사례가 다르면 같은 실패로 보지 않는다")
    void differentCaseIsNotSame() {
        var b = budget();
        assertThat(b.sameFailureAgain(List.of(new GenCheckResultDto("설계도 형식", false, "사례 Q1 의 근거가 없습니다")))).isFalse();
        assertThat(b.sameFailureAgain(List.of(new GenCheckResultDto("설계도 형식", false, "사례 Q2 의 근거가 없습니다")))).isFalse();
    }

    @Test
    @DisplayName("378: 표 칸의 '2026-11-30'은 사건일이라 작성일이 11-17에 머물지 않고 11-30으로 오른다")
    void tableDateIsEvent() {
        var pages = List.of("작성일: 2026-11-17\n\n## 결정 사항\n\n| 결정 | 근거 | 기한 |\n| --- | --- | --- |\n| 입고 확대 | 2026-11-30 회의 의결 내용을 바탕으로 | 2026-12-01 |\n");
        assertThat(DocDateFixService.reconcile("2026-11-17", pages)).isEqualTo("2026-11-30");
    }

    @Test
    @DisplayName("379: 본문 과거형 사건이 09-30이고 첫 기한도 09-30이면 작성일을 기한 전날로 누르지 않는다")
    void pastEventBeatsSameDayDeadline() {
        var pages = List.of("작성일: 2026-09-29\n\n## 처리\n2026-09-30 정태민 주임이 급식 용기 점검을 진행함.\n\n| 항목 | 기한 |\n| --- | --- |\n| 보고 | 2026-09-30 |\n");
        assertThat(DocDateFixService.reconcile("2026-09-29", pages)).isEqualTo("2026-09-30");
    }

    @Test
    @DisplayName("375/376/377 필러: '기한' 칸의 '청구 및 입금 대조 완료' 행 날짜는 사건일이라 작성일이 그 뒤가 된다")
    void finishedRowInDeadlineColumnIsEvent() {
        var pages = List.of("작성일: 2026-06-05\n\n| 항목 | 기한 | 상태 |\n| --- | --- | --- |\n| 청구 및 입금 대조 완료 | 2026-06-17 | 완료 |\n");
        assertThat(DocDateFixService.bounds(pages).earliestDeadline()).isNull();
        assertThat(DocDateFixService.reconcile("2026-06-05", pages)).isEqualTo("2026-06-17");
    }

    @Test
    @DisplayName("376 필러: 본문 과거형 사건 중 가장 늦은 날짜(10-18)까지 작성일 하한을 올린다")
    void latestPastEventRaisesDate() {
        var pages = List.of("작성일: 2026-10-16\n\n## 경과\n2026-10-17 야시장 행사를 진행했다.\n2026-10-18 철수를 마침.\n");
        assertThat(DocDateFixService.reconcile("2026-10-16", pages)).isEqualTo("2026-10-18");
    }

    @Test
    @DisplayName("380: 머리글이 '예정일'인 표의 날짜는 기한이라 작성일이 그 앞이 된다")
    void plannedDateColumnIsDeadline() {
        var pages = List.of("작성일: 2026-04-29\n\n| 항목 | 예정일 |\n| --- | --- |\n| 현장 점검 | 2026-04-14 |\n| 서류 접수 | 2026-04-20 |\n");
        assertThat(DocDateFixService.bounds(pages).earliestDeadline()).isEqualTo("2026-04-14");
        assertThat(DocDateFixService.reconcile("2026-04-29", pages)).isEqualTo("2026-04-13");
    }

    @Test
    @DisplayName("377: 이미 올바른 작성일(기한 2주 전)과 앞날 계획 줄은 건드리지 않는다")
    void correctDateIsKept() {
        var pages = List.of("작성일: 2026-11-23\n\n## 계획\n보강 요청은 2026-12-07까지 마칠 예정이다.\n");
        assertThat(DocDateFixService.reconcile("2026-11-23", pages)).isEqualTo("2026-11-23");
    }

    @Test
    @DisplayName("378: 날짜를 앞에 붙인 '항목으로 편성함' 나열도 나열로 센다")
    void datePrefixedListsAreCaught() {
        String text = "2026-12-04 월보 검토에 사용할 기간 항목으로 편성함.\n"
                + "2026-12-04 업체군 구분 기준을 점검 항목으로 편성함.\n"
                + "2026-12-04 지연 사유 구분을 월보 항목으로 반영함.\n"
                + "2026-12-04 검사 일정을 주간 계획에 반영함.\n"
                + "2026-12-03 문서번호 구매-2026-0412 대조를 마쳤고 12건을 확인했다.\n";
        assertThat(TaskWritingService.circularHits(text)).hasSizeGreaterThanOrEqualTo(3).noneMatch(s -> s.contains("12건"));
    }

    @Test
    @DisplayName("376/379: '연결함, 편성함, 계획임, 제안함' 끝말과 쉼표로 이은 긴 목적어도 걸린다")
    void newEndingsAreCaught() {
        String text = "회계실은 임대료 청구대장, 입금 확인대장, 월보 결재본의 기간 항목을 월보 검토 일정으로 연결함.\n"
                + "관리실은 수납 대조 결과를 다음 보고서에 반영하는 일정으로 제안함.\n"
                + "협력실은 포장 보강 요청을 다음 회의 안건에 올릴 계획임.\n"
                + "재무실은 지급 내역을 항목별로 편성함.\n"
                + "3월 9일에 이체 대조서를 갱신했다.\n";
        assertThat(TaskWritingService.circularHits(text)).hasSizeGreaterThanOrEqualTo(3);
    }

    @Test
    @DisplayName("금액이나 건수가 든 문장은 날짜를 지워도 사건이라 나열로 세지 않는다")
    void numberedSentencesStayEvents() {
        String text = "2026-12-04 지급액 360000원을 월보 항목으로 반영함.\n"
                + "2026-12-04 지연 3건을 점검 항목으로 편성함.\n"
                + "2026-12-04 비율 62%를 보고 항목으로 연결함.\n"
                + "2026-12-04 총 5건을 일정으로 제안함.\n";
        assertThat(TaskWritingService.circularHits(text)).isEmpty();
    }

    @Test
    @DisplayName("379: 같은 날짜가 한 문서에 8번 넘게 나오면 군더더기 경고가 뜬다")
    void repeatedDateWarns() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 9; i++) sb.append("2026-09-30 담당자 ").append(i).append("번이 항목을 반영함.\n");
        assertThat(TaskWritingService.repeatedDates(sb.toString())).hasSize(9);
        assertThat(TaskWritingService.fillerCheck(sb.toString()).ok()).isFalse();
        assertThat(TaskWritingService.repeatedDates("2026-09-30 접수함.\n2026-10-01 처리함.\n")).isEmpty();
    }
}
