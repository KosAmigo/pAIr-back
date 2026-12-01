package com.pair.infra.xlsx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class XlsxRosterCsvTest {

    @Test
    void 따옴표_안의_쉼표는_칸_구분이_아니다() {
        assertThat(XlsxRosterService.parseCsv("\"홍, 길동\",a@b.com")).containsExactly(List.of("홍, 길동", "a@b.com"));
    }

    @Test
    void 따옴표_두_개는_따옴표_하나() {
        assertThat(XlsxRosterService.parseCsv("\"그는 \"\"안녕\"\" 했다\",x")).containsExactly(List.of("그는 \"안녕\" 했다", "x"));
    }

    @Test
    void 칸_중간의_따옴표는_글자_그대로() {
        assertThat(XlsxRosterService.parseCsv("a\"b,c")).containsExactly(List.of("a\"b", "c"));
    }

    @Test
    void 따옴표_안_줄바꿈은_한_레코드() {
        assertThat(XlsxRosterService.parseCsv("\"a\nb\",c\nd,e")).containsExactly(List.of("a\nb", "c"), List.of("d", "e"));
    }

    @Test
    void 맨_앞_BOM은_버린다() {
        assertThat(XlsxRosterService.parseCsv("\uFEFF이름,이메일")).containsExactly(List.of("이름", "이메일"));
    }

    @Test
    void CRLF와_CR도_줄_끝이고_빈_줄은_레코드로_남는다() {
        assertThat(XlsxRosterService.parseCsv("a,b\r\n\r\nc,d\re,f")).containsExactly(
                List.of("a", "b"), List.of(""), List.of("c", "d"), List.of("e", "f"));
    }

    @Test
    void 마지막_줄_끝_줄바꿈이_없어도_읽는다() {
        assertThat(XlsxRosterService.parseCsv("a,b\nc,")).containsExactly(List.of("a", "b"), List.of("c", ""));
    }

    @Test
    void 닫히지_않은_따옴표는_오류() {
        assertThatThrownBy(() -> XlsxRosterService.parseCsv("\"a,b")).isInstanceOf(IllegalArgumentException.class);
    }
}
