package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.ReviewResultDto.Violation;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 비개발 9차 검토(2026-12-05) 반영: 9차 과제 문장을 고정 입력으로 */
class BizReview9Test {

    @Test
    @DisplayName("361/354/355/360/362: '2026-04-01부터 2026-06-30까지' 기간은 기한이 아니라 대상 기간이라 작성일을 시작 전날로 밀지 않는다")
    void periodRangeIsNotDeadline() {
        var pages = List.of("작성일: 2026-03-31\n\n## 대조 범위\n대조 대상은 2026-04-01부터 2026-06-30까지의 처리 건이다.\n");
        assertThat(DocDateFixService.isDeadlineText("대조 대상은 2026-04-01부터 2026-06-30까지의 처리 건이다.")).isFalse();
        assertThat(DocDateFixService.bounds(pages).earliestDeadline()).isNull();
        // 대상 기간(06-30)이 끝난 다음 날이 작성일의 하한이다
        assertThat(DocDateFixService.reconcile("2026-03-31", pages)).isEqualTo("2026-07-01");
    }

    @Test
    @DisplayName("361/306: '마감본별 거래 선택 시작일을 1월 1일로'의 마감본은 명사라 기한이 아니고, 작성일이 2025-12-31로 당겨지지 않는다")
    void closedNounIsNotDeadline() {
        String line = "회수대장 마감본별 거래 선택 시작일을 1월 1일로 저장했다.";
        assertThat(DocDateFixService.isDeadlineText(line)).isFalse();
        var pages = List.of("작성일: 2026-06-30\n\n## 경과\n" + line + "\n6월 월보 결재본에 1700개를 적었다.\n");
        assertThat(DocDateFixService.reconcile("2026-06-30", pages)).isEqualTo("2026-07-01");
        assertThat(DocDateFixService.reconcile("2026-02-02", pages)).isEqualTo("2026-07-01");
    }

    @Test
    @DisplayName("359/360/362: 따옴표 안의 말과 진짜 기한은 구별한다")
    void quotedAndRealDeadline() {
        assertThat(DocDateFixService.isDeadlineText("표시는 \"마감 기한\"으로 적었다.")).isFalse();
        assertThat(DocDateFixService.isDeadlineText("보완은 2026-12-07까지 마친다.")).isTrue();
        assertThat(DocDateFixService.isDeadlineText("결정 기한은 2026-12-07이다.")).isTrue();
        assertThat(DocDateFixService.isDeadlineText("마감일은 9월 3일이다.")).isTrue();
    }

    @Test
    @DisplayName("359/360/362: 사건일 없이 기한만 있는 문서의 작성일이 기한과 석 달씩 벌어지면 기한 2주 전 평일로 당긴다")
    void farDatesAreBroughtNearDeadline() {
        var pages = List.of("작성일: 2026-02-17\n\n| 항목 | 기한 |\n| --- | --- |\n| 보강 | 2026-12-07 |\n| 안내 | 2026-12-14 |");
        assertThat(DocDateFixService.reconcile("2026-02-17", pages)).isEqualTo("2026-11-23");
        var near = List.of("작성일: 2026-11-20\n\n| 항목 | 기한 |\n| --- | --- |\n| 보강 | 2026-12-07 |");
        assertThat(DocDateFixService.reconcile("2026-11-20", near)).isEqualTo("2026-11-20");
    }

    @Test
    @DisplayName("361: 진짜 기한이 있으면 기한 앞이 이긴다(기한 이전 작성일 유지)")
    void realDeadlineStillWins() {
        var pages = List.of("작성일: 2026-09-24\n\n## 결정\n결정 기한은 2026-09-03까지이다.\n2026-08-20 회의를 열었다.");
        assertThat(DocDateFixService.reconcile("2026-09-24", pages)).isEqualTo("2026-09-02");
    }

    @Test
    @DisplayName("8차 306: 작성일 2025-12-31 회의록이 2026년 6월 월보와 9월 기한을 다루면 6월 말 이후, 기한 전으로 맞춘다")
    void lastRoundSixThreeZero() {
        var pages = List.of("작성일: 2025-12-31\n\n## 논의\n2026년 6월 월보 결재본에 1700개를 적었다.\n거래 선택 시작일은 마감본 기준 1월 1일이다.\n\n| 결정 | 기한 |\n| --- | --- |\n| 보완 | 2026-09-02 |");
        assertThat(DocDateFixService.reconcile("2025-12-31", pages)).isEqualTo("2026-08-19");
    }

    @Test
    @DisplayName("354/355/359: '올림, 배정함, 정리함, 구분함, 통지합니다' 나열이 20% 넘으면 걸리고, 사건 문장이 섞인 문서는 걸리지 않는다")
    void routeListsAreCaught() {
        String empty = "성장지원실은 수강 보고를 검토 항목으로 올림.\n"
                + "역량지원실은 보강 안내를 담당 구분으로 배정함.\n"
                + "고객지원실은 문의 내용을 유형별로 정리함.\n"
                + "채널지원실은 반품 문구를 채널 기준으로 구분함.\n"
                + "재무실은 결과를 각 부서에 통지합니다.\n"
                + "7월 9일에 접수 12건을 처리했다.\n"
                + "7월 10일에 접수 8건을 반려했다.";
        assertThat(TaskWritingService.circularHits(empty)).hasSizeGreaterThanOrEqualTo(5).noneMatch(s -> s.contains("12건"));
        String mixed = "3월 4일에 박OO 과장이 대조표 12건을 받아 3월 6일에 회신했다.\n"
                + "3월 7일에 접수 20건 중 4건을 반려했다.\n"
                + "3월 8일에 재처리 6건을 마쳤다.\n"
                + "3월 9일에 이체 대조서를 갱신했다.\n"
                + "3월 10일에 안내문 5건을 발송했다.\n"
                + "3월 11일에 지연 사유 3건을 정리함.\n"
                + "3월 12일에 담당 회의를 열었다.\n"
                + "채널지원실은 반품 문구를 채널 기준으로 구분함.\n"
                + "재무실은 결과를 각 부서에 통지합니다.\n"
                + "고객지원실은 문의 내용을 유형별로 정리함.\n"
                + "3월 13일에 환급 7건을 확인했다.\n"
                + "3월 14일에 이월 2건을 처리했다.\n"
                + "3월 15일에 재발송 9건을 마쳤다.\n"
                + "3월 16일에 환불 4건을 마쳤다.\n"
                + "3월 17일에 승인 1건을 받았다.\n"
                + "3월 18일에 보완 서류 3건을 받았다.\n"
                + "3월 19일에 반송 2건을 접수했다.\n"
                + "3월 20일에 수정본 5건을 보냈다.\n"
                + "3월 21일에 점검 4건을 마쳤다.";
        assertThat(TaskWritingService.circularHits(mixed)).isEmpty();
    }

    @Test
    @DisplayName("361/362: 60분 과제는 계획 자료 전체가 1.72배에 닿지 않으면 필러를 더 두게 하고, 파일 수 상한이면 1.575배만 본다")
    void sixtyMinutePlanNeedsMargin() {
        String r1 = "자료/경영관리팀 월간 보고서.pdf", r2 = "자료/순환지원실 회의록.pdf", csv = "자료/캠페인 실적.csv";
        var docs = List.of(new com.pair.domain.taskgen.dto.BlueprintDto.Doc(r1, "보고서"), new com.pair.domain.taskgen.dto.BlueprintDto.Doc(r2, "회의록"));
        var few = BizLengthServiceTest.bp(docs, List.of(r1, r2, csv), List.of(new com.pair.domain.taskgen.dto.BlueprintDto.Filler("자료/홍보파트 보고서.pdf", "홍보"),
                new com.pair.domain.taskgen.dto.BlueprintDto.Filler("자료/물류지원팀 회의록.pdf", "물류")));
        assertThat(BizLengthService.planMinRatio(few, 60)).isEqualTo(BizLengthService.LONG_PLAN_MIN_RATIO);
        assertThat(BizLengthService.planMinRatio(few, 40)).isEqualTo(BizLengthService.TOTAL_PLAN_MIN_RATIO);
        var full = BizLengthServiceTest.bp(docs, List.of(r1, r2, csv), java.util.stream.IntStream.range(0, 9)
                .mapToObj(i -> new com.pair.domain.taskgen.dto.BlueprintDto.Filler("자료/팀" + i + " 보고서.pdf", "내용")).toList());
        assertThat(BizLengthService.planMinRatio(full, 60)).isEqualTo(BizLengthService.TOTAL_PLAN_MIN_RATIO);
    }

    @Test
    @DisplayName("검수 점검: '위반은 아닙니다', '해당하지 않음', '문제 없음'으로 끝나는 지적은 스스로 부정한 것으로 본다")
    void selfDeniedWider() {
        assertThat(TaskReviewService.selfDenied(new Violation("M2", "q", "l", "지난 값 대조로 정해지므로 위반은 아닙니다"))).isTrue();
        assertThat(TaskReviewService.selfDenied(new Violation("C2", "q", "l", "문제 없음으로 확인되므로 이 항목은 해당하지 않음"))).isTrue();
        assertThat(TaskReviewService.selfDenied(new Violation("C2", "q", "l", "문제가 없습니다"))).isTrue();
        assertThat(TaskReviewService.selfDenied(new Violation("M2", "q", "l", "해당하지 않는 보기는 지우고 기준을 문항에 적으세요"))).isFalse();
        assertThat(TaskReviewService.selfDenied(new Violation("M2", "q", "l", "문제 없는 값으로 바꾸세요"))).isFalse();
    }
}
