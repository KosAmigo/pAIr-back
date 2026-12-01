package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** 비개발 과제 CSV 표: 공용 파서를 쓰되 AI 자료라 관대하게 읽는다 */
class BizTableCsvTest {

    @Test
    void 맨_앞_BOM은_열_이름에_붙지_않는다() {
        assertThat(BizTableService.parseCsv("\uFEFF월,매출\n2026-10,\"8,430\"\n").getFirst()).containsExactly("월", "매출");
    }

    @Test
    void 칸_중간_따옴표가_옆_칸을_삼키지_않는다() {
        assertThat(BizTableService.parseCsv("x,y\na\"b,1\n")).containsExactly(List.of("x", "y"), List.of("a\"b", "1"));
    }

    @Test
    void 닫히지_않은_따옴표도_오류_없이_읽고_빈_줄은_건너뛴다() {
        assertThat(BizTableService.parseCsv("x,y\n\n,\n\"열림,1\n")).containsExactly(List.of("x", "y"), List.of("열림,1"));
    }
}
