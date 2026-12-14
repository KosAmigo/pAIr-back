package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** AI 글에 달력에 없는 날짜(2월 30일 등)가 하나 섞여도 날짜 고치기가 예외로 멈추지 않는다 */
class DocDateBadDateTest {

    static final List<String> PAGES = List.of("""
            문서번호: A-2026-0001
            작성일: 2026-09-01

            점검은 2026-02-30 에 마쳤다. 보고는 2026-08-20 까지 올린다.

            | 항목 | 기한 |
            | --- | --- |
            | 점검 | 2026-02-31 |
            | 보고 | 2026-08-25 |
            """);

    @Test
    @DisplayName("공통 도구: 달력에 없는 날짜는 비어 있고, 있는 날짜는 읽는다")
    void parse() {
        assertThat(DateParseService.iso("2026-02-30")).isEmpty();
        assertThat(DateParseService.iso("2026-13-01")).isEmpty();
        assertThat(DateParseService.iso(null)).isEmpty();
        assertThat(DateParseService.iso("2026-02-28")).contains(LocalDate.of(2026, 2, 28));
        assertThat(DateParseService.of(2026, 2, 30)).isEmpty();
        assertThat(DateParseService.valid("2024-02-29")).isTrue();
    }

    @Test
    @DisplayName("윤일이 없는 해로 연도만 바꾸면 2월 28일로 보정한다")
    void withYearLeap() {
        assertThat(DateParseService.withYear("2024-02-29", 2026)).contains("2026-02-28");
        assertThat(DateParseService.withYear("2024-02-30", 2026)).isEmpty();
    }

    @Test
    @DisplayName("본문에 2월 30일이 있어도 날짜 범위를 읽고 예외가 나지 않는다")
    void boundsSkipsBadDates() {
        DocDateFixService.Bounds b = DocDateFixService.bounds(PAGES);

        assertThat(b.earliestDeadline()).isEqualTo("2026-08-20");
        assertThat(DocDateFixService.dates("2026-02-30와 2월 30일과 2026-03-01")).containsExactly("2026-03-01");
    }

    @Test
    @DisplayName("작성일 조정, 기한 밀기, 먼 날짜 당기기, 연도 맞추기가 나쁜 날짜 앞에서 멈추지 않는다")
    void fixersSurviveBadDates() {
        assertThat(DocDateFixService.reconcile("2026-09-01", PAGES)).isNotNull();
        assertThat(DocDateFixService.shiftDeadlines(PAGES, "2026-09-01")).isNotNull();
        assertThat(DocDateFixService.pullFarDates(PAGES, "2026-09-01")).isNotNull();
        assertThat(DocDateFixService.pullStrayDates(PAGES, "2026-09-01")).isNotNull();
        assertThat(DocDateFixService.shiftPlanRows(PAGES, "2026-09-01")).isNotNull();
        assertThat(DocDateFixService.reconcile("2026-02-30", PAGES)).isEqualTo("2026-02-30");

        List<String> oldYear = List.of("문서번호: A-2024-0001\n\n점검은 2024-02-29 에 했다. 2024-02-30 은 잘못 적은 날짜다.");
        List<String> moved = DocDateFixService.withYear(oldYear, "2026");
        assertThat(moved.getFirst()).contains("2026-02-28").contains("2024-02-30");
    }

    @Test
    @DisplayName("기한 말이 붙은 날짜를 옮길 때 달력에 없는 날짜는 그대로 둔다")
    void shiftKeepsBadDate() {
        List<String> shifted = DocDateFixService.shiftDeadlines(List.of("작성일: 2026-09-01\n\n보고는 2026-08-20 까지, 점검은 2026-02-30 까지 올린다."), "2026-09-01");

        assertThat(shifted.getFirst()).contains("2026-02-30");
    }
}
