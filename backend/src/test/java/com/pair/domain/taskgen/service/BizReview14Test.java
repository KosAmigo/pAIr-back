package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.infra.ai.AiUnavailableException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 14차 검토(2026-12-05) 반영: 보고서 부록의 실제 문장과 표 사례를 고정 입력으로 */
class BizReview14Test {

    private static final String HEAD = "문서 종류: 보고서\n회사명: 대성상사\n문서번호: 홍보-2026-7863\n작성일: 2026-12-12\n작성 부서: 홍보팀\n\n";

    @Test
    @DisplayName("1: 표 행을 칸 나눈 글로 두면 내용 칸의 끝말(사용, 취급, 검토 항목)이 보인다")
    void plainKeepTablesKeepsCells() {
        String page = "| 항목 | 상태 | 담당 | 기한 |\n| --- | --- | --- | --- |\n| 월·팀 | 실적 검토의 구분 항목으로 접수 검토에 사용 | 오다은 주임 | 2026-10-02 |\n";
        assertThat(PdfMarkdownService.plainKeepTables(page)).contains("| 월·팀 | 실적 검토의 구분 항목으로 접수 검토에 사용 | 오다은 주임 | 2026-10-02 |").doesNotContain("---");
        // 기존 plain 은 칸을 공백으로 이어 끝말이 날짜 칸이 된다
        assertThat(PdfMarkdownService.plain(page)).contains("월·팀 실적 검토의 구분 항목으로 접수 검토에 사용 오다은 주임 2026-10-02");
    }

    @Test
    @DisplayName("1: 14차 심사실 보고서의 업무 경로 문장과 표 행이 나열로 걸리고, 사실 문장은 걸리지 않는다")
    void listEndingsOfNeededReport() {
        String text = "공개회 준비에 필요한 자료 전달 방식과 전사 비용 검토를 사업팀과 자료팀의 업무와 함께 다룸.\n"
                + "제출 목록 검토에는 오다은 주임과 한하늘 과장이 참여함.\n"
                + "신청 검토 업무에서는 신청액과 신청서의 사용처를 다루며, 자료 검토 업무에서는 음성 분량과 제출 목록을 다룸.\n"
                + "실적 검토 업무에서는 월, 팀, 접수분을 구분 항목으로 취급함.\n"
                + "8월 지역 기록 수집 프로그램 심사표의 한솔 팀 인터뷰 실적 요건 판정은 기준 미충족.\n"
                + "| 항목 | 상태 | 담당 | 기한 |\n"
                + "| 월·팀·접수분 | 실적 검토의 구분 항목으로 접수 검토에 사용 | 오다은 주임 | 2026-10-02 |\n"
                + "| 신청액·사용처 | 사업팀과 심사실의 신청 내용 검토 항목 | 김지원 과장 | 2026-10-06 |\n"
                + "| 음성·촬영 사진 | 자료팀의 제출 목록 검토 대상 | 한하늘 과장 | 2026-10-07 |\n";
        List<String> hits = TaskWritingService.neededListHits(text, s -> s.contains("한솔"));
        assertThat(hits).hasSize(7).noneMatch(s -> s.contains("한솔"));
    }

    @Test
    @DisplayName("1: 끝말이 같아도 숫자가 든 사건 문장은 나열이 아니다")
    void numberedSentenceIsNotList() {
        String text = "8월 승인 합계 780000원을 확인하고 12건을 담당함.\n9월 신청 3건을 심사실이 맡음.\n접수 12건을 처리하며 반려 2건을 다룸.\n";
        assertThat(TaskWritingService.neededListHits(text, s -> false)).isEmpty();
    }

    @Test
    @DisplayName("2: 크레딧이 바닥나 검사를 못 한 과제는 통과로 저장하지 않고 실패로 끝낸다")
    void creditShortFailsGeneration() {
        GenCheckResultDto credit = new GenCheckResultDto("품질 게이트 검사 호출 실패", false,
                "품질 게이트 검사를 하지 못했어요(품질 게이트 검사 호출 실패: [단계 REVIEW2:LEAK, gpt-6.1-terra] OpenAI gpt-6.1-terra AI 크레딧이 부족합니다. 충전한 뒤 다시 시도하세요.)", GenCheckResultDto.WARN);
        assertThatThrownBy(() -> TaskGeneratorService.failIfCreditShort(List.of(credit))).isInstanceOf(AiUnavailableException.class).hasMessageContaining("크레딧");
        GenCheckResultDto other = new GenCheckResultDto("AI 단독 풀이", true, "AI 단독 풀이를 확인하지 못했어요(호출 실패: 시간 초과)", GenCheckResultDto.WARN);
        TaskGeneratorService.failIfCreditShort(List.of(other));
    }

    @Test
    @DisplayName("3: 상태 칸이 '협의 완료, 인쇄물 전달 예정'이면 끝난 행이 아니라 기한 행이다")
    void mixedStatusRowIsStillOpen() {
        String page = HEAD + "| 항목 | 상태 | 담당 | 기한 |\n| --- | --- | --- | --- |\n"
                + "| 주민센터 포스터 | 안내판 게시 협의 완료, 인쇄물 전달 예정 | 오태민 대리 | 2026-08-10 |\n"
                + "| 안내문 | 협의 완료 | 오태민 대리 | 2026-08-11 |\n";
        // 앞 행은 아직 열려 있어 기한이고, 뒤 행은 끝난 일이라 사건일이다
        assertThat(DocDateFixService.bounds(List.of(page)).earliestDeadline()).isEqualTo("2026-08-10");
        assertThat(DocDateFixService.bounds(List.of(page)).earliestEvent()).isEqualTo("2026-08-11");
    }

    @Test
    @DisplayName("3: 작성일 앞쪽과 먼 앞날 쪽의 벗어난 기한은 따로 작성일 가까이로 옮긴다")
    void strayDatesOnBothSides() {
        String page = HEAD + "| 항목 | 상태 | 담당 | 기한 |\n| --- | --- | --- | --- |\n"
                + "| 포스터 | 전달 예정 | 오태민 대리 | 2026-08-10 |\n"
                + "| 안내문 | 협의 중 | 오태민 대리 | 2026-08-12 |\n"
                + "| 문구 | 작성 중 | 임소연 팀장 | 2027-04-25 |\n"
                + "| 기록지 | 작성 중 | 김지원 과장 | 2027-05-05 |\n";
        String out = String.join("\n", DocDateFixService.pullStrayDates(List.of(page), "2026-12-12"));
        assertThat(out).doesNotContain("2026-08-10", "2026-08-12", "2027-04-25", "2027-05-05");
        assertThat(out).contains("2026-12-14", "2026-12-16");
        // 앞쪽 두 날짜는 2일 간격, 뒤쪽 두 날짜는 10일 간격을 지킨다
        assertThat(out).contains("| 2026-12-14 |").contains("| 2026-12-24 |");
    }

    @Test
    @DisplayName("3: 머리글이 '날짜'인 건의 표의 '…검토하는 안' 행이 작성일 앞이면 작성일 뒤로 민다")
    void suggestionTableWithDateHeader() {
        String page = "문서 종류: 보고서\n작성일: 2026-10-16\n\n| 날짜 | 담당 | 내용 |\n| --- | --- | --- |\n"
                + "| 2026-10-07 | 조다은 주임 | 가온 상담 일지의 참여 방법 문의를 살펴보고 전화 응대 내용을 검토하는 안 |\n"
                + "| 2026-10-12 | 박지원 대리 | 라온 감사장의 승인 문안과 지역 활동 사진 배치를 살펴보는 안 |\n";
        String out = String.join("\n", DocDateFixService.shiftPlanRows(List.of(page), "2026-10-16"));
        assertThat(out).doesNotContain("2026-10-07", "2026-10-12");
        assertThat(out).contains("| 2026-10-19 |").contains("| 2026-10-24 |");
    }

    @Test
    @DisplayName("5: 요구사항 번호가 1, 2, 2, 3, 4 로 겹치면 1부터 다시 매기고, 이미 이어지면 그대로 둔다")
    void requirementNumbersRenumbered() {
        List<String> broken = List.of("1. 결론을 작성하세요.", "2. 근거 3개를 작성하세요.", "2. " + TaskWritingService.PLAIN_REQUIREMENT, "3. 판단을 작성하세요.", "4. 리스크를 작성하세요.");
        assertThat(TaskWritingService.plainRequirements(broken)).containsExactly("1. 결론을 작성하세요.", "2. 근거 3개를 작성하세요.",
                "3. " + TaskWritingService.PLAIN_REQUIREMENT, "4. 판단을 작성하세요.", "5. 리스크를 작성하세요.");
        List<String> fine = List.of("1) 결론을 작성하세요.", "2) 근거를 작성하세요.");
        assertThat(TaskWritingService.plainRequirements(fine)).isEqualTo(fine);
    }

    @Test
    @DisplayName("4: 모든 문서(필러 포함)에서 글 없는 목록 줄을 지운다")
    void emptyListLineRemovedFromAnyDocument() {
        String page = HEAD + "1. 안건\n- 접수 현황 공유\n-\n- 후속 일정 협의\n";
        String out = String.join("\n", DocShapeFixService.fixed("회의록", List.of(page)));
        assertThat(out).contains("- 접수 현황 공유", "- 후속 일정 협의");
        assertThat(TaskWritingService.hasEmptyListLine(out)).isFalse();
    }
}
