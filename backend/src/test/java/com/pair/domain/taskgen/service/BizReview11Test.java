package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 11차 검토(2026-12-05) 반영: 보고서 부록 1의 실제 날짜 표 사례와 문장을 고정 입력으로 */
class BizReview11Test {

    private static final String MEETING_HEAD = "문서 종류: 회의록\n작성일: 2026-11-24\n일시: 2026-11-24 10:00\n\n";

    @Test
    @DisplayName("391 사업실: '원천 항목 확인' 같은 업무 문장은 끝난 일이 아니라서 결정 기한 11-23이 작성일을 11-20으로 누른다")
    void meetingDeadlineBeatsWorkSentenceConfirm() {
        var pages = List.of(MEETING_HEAD + "## 결정 사항\n\n| 결정 | 담당 | 기한 |\n| --- | --- | --- |\n"
                + "| 원천 항목 확인 | 정소연 주임 | 2026-11-23 |\n| 첨부 항목 확인 | 조민수 팀장 | 2026-11-27 |\n");
        assertThat(DocDateFixService.bounds(pages).earliestDeadline()).isEqualTo("2026-11-23");
        assertThat(DocDateFixService.reconcile("2026-11-24", pages)).isEqualTo("2026-11-20");
    }

    @Test
    @DisplayName("상태 칸 값이 '완료'인 행만 끝난 일이다: 같은 표에서도 상태 칸이 없으면 '확인' 문장은 기한을 그대로 둔다")
    void finishedOnlyInStatusColumn() {
        var withStatus = List.of("작성일: 2026-06-05\n\n| 항목 | 기한 | 상태 |\n| --- | --- | --- |\n| 입금 대조 | 2026-06-17 | 입금 확인 |\n");
        assertThat(DocDateFixService.bounds(withStatus).earliestDeadline()).isNull();
        var noStatus = List.of("작성일: 2026-06-05\n\n| 항목 | 기한 |\n| --- | --- |\n| 입금 확인 | 2026-06-17 |\n");
        assertThat(DocDateFixService.bounds(noStatus).earliestDeadline()).isEqualTo("2026-06-17");
    }

    @Test
    @DisplayName("399 편성실: 일시 08-31인데 결정 기한 08-25~08-28이면 작성일은 08-24로 내려간다")
    void meeting399() {
        var pages = List.of("작성일: 2026-08-31\n\n## 결정 사항\n\n| 결정 | 기한 |\n| --- | --- |\n| 배정 확인 | 2026-08-25 |\n| 편성 확인 | 2026-08-28 |\n\n"
                + "## 후속 조치\n\n| 조치 | 기한 |\n| --- | --- |\n| 일정 확인 | 2026-08-26 |\n");
        assertThat(DocDateFixService.reconcile("2026-08-31", pages)).isEqualTo("2026-08-24");
    }

    @Test
    @DisplayName("398 공간지원실: 일시 05-18인데 기한 04-15~04-24이면 작성일은 04-14")
    void meeting398() {
        var pages = List.of("작성일: 2026-05-18\n\n| 결정 | 기한 |\n| --- | --- |\n| 시제품 확인 | 2026-04-15 |\n| 보완 확인 | 2026-04-24 |\n");
        assertThat(DocDateFixService.reconcile("2026-05-18", pages)).isEqualTo("2026-04-14");
    }

    @Test
    @DisplayName("400 기록실: 사건 줄이 10-07이고 기한도 10-07이면 작성일은 10-08에 두고 기한을 뒤로 민다")
    void meeting400ShiftsDeadlines() {
        var pages = List.of("작성일: 2026-10-08\n\n## 후속 조치\n\n| 조치 | 담당 | 기한 |\n| --- | --- | --- |\n"
                + "| 2026-10-07 승인월 기준 검토 | 한지원 대리 | 2026-10-07 |\n| 안내 표지 보완 | 오수진 팀장 | 2026-10-12 |\n");
        assertThat(DocDateFixService.reconcile("2026-10-08", pages)).isEqualTo("2026-10-08");
        List<String> shifted = DocDateFixService.shiftDeadlines(pages, "2026-10-08");
        assertThat(shifted.getFirst()).contains("| 2026-10-09 |").contains("| 2026-10-14 |").contains("2026-10-07 승인월 기준 검토").doesNotContain("| 2026-10-07 |");
        assertThat(DocDateFixService.bounds(shifted).earliestDeadline()).isEqualTo("2026-10-09");
    }

    @Test
    @DisplayName("기한이 작성일 뒤이면 기한은 그대로 둔다")
    void shiftNotNeeded() {
        var pages = List.of("작성일: 2026-10-01\n\n| 조치 | 기한 |\n| --- | --- |\n| 검토 | 2026-10-05 |\n");
        assertThat(DocDateFixService.shiftDeadlines(pages, "2026-10-01")).isSameAs(pages);
    }

    @Test
    @DisplayName("401 정책지원실: 작성일 10-31, 본문 9월 30일, 기한 10-02~10-07이면 작성일은 10-01")
    void report401() {
        var pages = List.of("작성일: 2026-10-31\n\n## 경과\n\n9월 30일 정소연 주임이 계수기 점검을 진행함.\n\n## 건의\n\n2026-10-08까지 오수진 팀장에게 제출한다.\n\n"
                + "| 조치 | 담당 | 기한 | 상태 |\n| --- | --- | --- | --- |\n| 원천 항목 확인 | 정소연 주임 | 2026-10-02 | 진행 중 |\n| 첨부 항목 확인 | 한지원 대리 | 2026-10-07 | 진행 중 |\n");
        assertThat(DocDateFixService.reconcile("2026-10-31", pages)).isEqualTo("2026-10-01");
    }

    @Test
    @DisplayName("391 시설실: 작성일 08-17인데 본문이 04-30 현재, 기한 05-04~05-08이면 05-01로 당긴다")
    void facility391() {
        var pages = List.of("작성일: 2026-08-17\n\n## 현황\n\n2026-04-30 현재 정산 대조서를 요청한 상태이다.\n\n| 항목 | 기한 | 상태 |\n| --- | --- | --- |\n| 설치비 확인 | 2026-05-04 | 대기 |\n| 보완 확인 | 2026-05-08 | 대기 |\n");
        assertThat(DocDateFixService.reconcile("2026-08-17", pages)).isEqualTo("2026-05-01");
    }

    @Test
    @DisplayName("402 고객지원실: 기한 없이 본문이 04-13~04-22인데 작성일이 10-12이면 04-23으로 당긴다")
    void mailFarFromBody402() {
        var pages = List.of("보낸 날짜: 2026-10-12\n\n접수 현황입니다.\n2026-04-13 접수 문의 6건을 받았다.\n2026-04-22 답변을 보냈다.\n");
        assertThat(DocDateFixService.reconcile("2026-10-12", pages)).isEqualTo("2026-04-23");
    }

    @Test
    @DisplayName("작성일이 본문 마지막 날짜보다 30일 이내로 뒤이면 그대로 둔다")
    void closeDateIsKept() {
        var pages = List.of("보낸 날짜: 2026-05-10\n\n2026-04-22 답변을 보냈다.\n");
        assertThat(DocDateFixService.reconcile("2026-05-10", pages)).isEqualTo("2026-05-10");
    }

    @Test
    @DisplayName("399 안전실 / 402 산지연계실: '살펴봄', '마쳤습니다'로 끝난 과거 사건도 작성일 하한이다")
    void pastEndings() {
        var safety = List.of("작성일: 2026-09-04\n\n## 경과\n\n2026-09-09 구급함 상태를 살펴봄.\n\n| 조치 | 기한 |\n| --- | --- |\n| 보완 | 2026-09-14 |\n");
        assertThat(DocDateFixService.reconcile("2026-09-04", safety)).isEqualTo("2026-09-09");
        var mail = List.of("보낸 날짜: 2026-11-18\n\n2026-11-19 선별을 마쳤습니다.\n2026-11-20 출고 준비를 두었습니다.\n");
        assertThat(DocDateFixService.reconcile("2026-11-18", mail)).isEqualTo("2026-11-20");
    }

    @Test
    @DisplayName("401 재정관리실: 본문 날짜가 모두 2024년이면 문서번호, 작성일 연도(2026)에 맞춘다")
    void bodyYearMismatch() {
        var pages = List.of("작성일: 2026-12-11\n\n## 점검\n\n2024-08-21 계수기를 점검했다.\n\n| 조치 | 기한 |\n| --- | --- |\n| 교체 | 2024-12-13 |\n");
        List<String> fixed = DocDateFixService.withYear(pages, "2026");
        assertThat(fixed.getFirst()).contains("2026-08-21").contains("| 2026-12-13 |").contains("작성일: 2026-12-11").doesNotContain("2024");
        var mixed = List.of("작성일: 2026-12-11\n\n2025-08-21 지난해 점검을 했다. 2026-02-01 이번 점검을 했다.\n");
        assertThat(DocDateFixService.withYear(mixed, "2026")).isSameAs(mixed);
    }

    @Test
    @DisplayName("문장을 고친 뒤 작성일을 다시 맞춘다(redate): 고친 문장의 사건 날짜가 작성일 뒤이면 일시까지 같이 옮긴다")
    void redateAfterSentenceFix() {
        var pages = List.of("문서 종류: 회의록\n작성일: 2026-09-04\n일시: 2026-09-04 10:00\n\n## 경과\n\n2026-09-09 구급함 상태를 살펴봄.\n");
        List<String> out = DocKindService.redate("회의록", pages);
        assertThat(out.getFirst()).contains("2026-09-09 10:00").contains("2026-09-09").doesNotContain("작성일: 2026-09-04");
    }

    @Test
    @DisplayName("400 기록실, 399 성과실: '협의함, 정함, 업무 연락입니다, 적었습니다' 끝말 나열이 걸린다")
    void newCircularEndings() {
        String text = "기록실은 승인월 표기를 담당 부서가 배정하는 것으로 협의함.\n"
                + "회의록 정리 업무는 홍보실이 맡는 것으로 정함.\n"
                + "첨부 목록 확인은 지원실의 업무 연락입니다.\n"
                + "이용월 기준 설명을 메일 끝에 적었습니다.\n"
                + "2026-10-08 승인원장 합계 780000원을 대조했고 12건을 확인했다.\n";
        assertThat(TaskWritingService.circularHits(text)).hasSizeGreaterThanOrEqualTo(4).noneMatch(s -> s.contains("12건"));
    }

    @Test
    @DisplayName("401 협력조정실: '-'만 남은 빈 목록 줄을 찾고 지운다")
    void emptyListLines() {
        String page = "## 1. 안건\n\n-\n-\n- \n\n## 2. 논의\n\n- 9월 30일 계수기 점검 결과를 보고함\n";
        assertThat(TaskWritingService.hasEmptyListLine(page)).isTrue();
        List<String> cleaned = TaskWritingService.withoutEmptyListLines(List.of(page));
        assertThat(TaskWritingService.hasEmptyListLine(cleaned.getFirst())).isFalse();
        assertThat(cleaned.getFirst()).contains("- 9월 30일 계수기 점검 결과를 보고함");
        assertThat(TaskWritingService.hasEmptyListLine("- 사건 줄\n")).isFalse();
    }

    @Test
    @DisplayName("391, 399, 401 요구사항: '함정', '주의할 부분' 말이 든 줄은 일반 지시로 바뀐다")
    void requirementsLoseMetaWords() {
        List<String> out = TaskWritingService.plainRequirements(List.of(
                "필요한 자료만 골라 읽으세요.",
                "함정이 되는 규칙을 자료의 기준대로 값에 반영하세요.",
                "계산에서 주의할 부분을 자료의 기준에 맞게 처리하세요."));
        assertThat(out).containsExactly("필요한 자료만 골라 읽으세요.", TaskWritingService.PLAIN_REQUIREMENT);
        List<String> clean = List.of("월보에 들어갈 수치를 계산하세요.");
        assertThat(TaskWritingService.plainRequirements(clean)).isEqualTo(clean);
    }
}
