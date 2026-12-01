package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** 마크다운 → 회사 문서 PDF: 이어 쓰기, 표 안의 글, 머리말 제외, 옛 일반 글 호환 */
@Tag("slow")
class PdfHtmlServiceTest {

    private final PdfService maker = new PdfService();

    private static final String HEAD = "문서 종류: 보고서\n회사명: 한빛유통\n문서번호: HB-2026-041\n작성일: 2026-11-03\n작성 부서: 경영기획팀\n보안 등급: 대외비\n\n";

    private static int pages(byte[] pdf) throws Exception {
        try (PDDocument d = Loader.loadPDF(pdf)) { return d.getNumberOfPages(); }
    }

    @Test
    @DisplayName("AI 가 쓴 두 쪽은 PDF 한 장에 이어 찍히고, 표 안의 글이 pageTexts 에 들어가고 머리말·바닥글은 빠진다")
    void tableAndFlow() throws Exception {
        var r = maker.make("월간 보고", List.of(
                HEAD + "## 1. 요약\n- **이탈률**은 6.8%로 올랐다\n\n| 항목 | 금액 |\n|---|---|\n| 광고비 | 1,200,000 |\n| 배송비 | 340,000 |",
                "## 2. 후속\n둘째 쪽 본문입니다."));
        assertThat(pages(r.bytes())).isEqualTo(1);
        assertThat(r.pageTexts()).hasSize(1);
        assertThat(r.sectionPages()).containsExactly(List.of(1), List.of(1));
        String p1 = r.pageTexts().getFirst();
        assertThat(p1).contains("월간 보고").contains("광고비").contains("1,200,000").contains("이탈률").contains("경영기획팀")
                .contains("| 항목 | 금액 |").contains("| 광고비 | 1,200,000 |").contains("문서번호: HB-2026-041").contains("1. 요약").contains("- 이탈률은").contains("둘째 쪽 본문");
        assertThat(p1).doesNotContain("1 / 1").doesNotContain("**").doesNotContain("##").doesNotContain("|---");
    }

    @Test
    @DisplayName("문서 종류별 틀 5가지가 모두 PDF 를 만든다")
    void fiveKinds() throws Exception {
        for (String kind : List.of("회의록", "보고서", "정산서", "공문", "메일")) {
            var r = maker.make("t", List.of("문서 종류: " + kind + "\n문서번호: A-1\n\n## 내용\n본문 글", "## 둘째\n글"));
            assertThat(pages(r.bytes())).as(kind).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("마크다운 없는 옛 글은 지금처럼 찍힌다(AI 한 쪽 = PDF 한 쪽)")
    void legacyPlain() throws Exception {
        var r = maker.make("옛 문서", List.of("그냥 글입니다.\n둘째 줄", "둘째 쪽"));
        assertThat(pages(r.bytes())).isEqualTo(2);
        assertThat(r.pageTexts().getFirst()).contains("둘째 줄");
        assertThat(r.sectionPages()).containsExactly(List.of(1), List.of(2));
    }

    @Test
    @DisplayName("글꼴에 없는 글자는 마크다운 문서도 IllegalArgumentException")
    void emoji() {
        assertThatThrownBy(() -> maker.make("t", List.of("## 제목\n😀"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("plain 은 마크다운 기호를 걷어 낸다")
    void plain() {
        String t = PdfMarkdownService.plain("## 제목\n- **굵게** 글\n| a | b |\n|---|---|\n| 1 | 2 |");
        assertThat(t).isEqualTo("제목\n굵게 글\na b\n1 2");
    }

    @Test
    @DisplayName("긴 표는 쪽을 넘어가며 이어지고, 쪽별 글은 실제 PDF 쪽 경계에 나뉘고 이어진 표에는 머리 행이 다시 붙는다")
    void overflowSplit() throws Exception {
        String nl = String.valueOf((char) 10);
        StringBuilder rows = new StringBuilder("| 번호 | 내용 |" + nl + "|---|---|" + nl);
        for (int i = 1; i <= 70; i++) rows.append("| ").append(i).append(" | 행 ").append(i).append(" 내용 |").append(nl);
        var r = maker.make("긴 표", List.of("## 표" + nl + rows, "## 둘째" + nl + "글"));
        int pdfPages = pages(r.bytes());
        assertThat(pdfPages).isGreaterThan(1).isEqualTo(r.pageTexts().size());
        String all = String.join(nl, r.pageTexts());
        assertThat(all).contains("| 1 | 행 1 내용 |").contains("| 70 | 행 70 내용 |").contains("둘째");
        assertThat(r.pageTexts().get(1)).startsWith("| 번호 | 내용 |");
        // 섹션 → 실제 쪽: 표 섹션은 첫 쪽부터, 둘째 섹션은 마지막 쪽에서 끝난다
        assertThat(r.sectionPages().getFirst().getFirst()).isEqualTo(1);
        assertThat(r.sectionPages().get(1).getLast()).isEqualTo(pdfPages);
    }

    @Test
    @DisplayName("문항 근거 쪽 번호(AI 쪽)를 실제 PDF 쪽으로 바꾼다")
    void actualPages() {
        var r = new PdfService.Result(new byte[0], List.of("a", "b", "c"), List.of(List.of(1), List.of(1, 2), List.of(3)));
        assertThat(r.actualPages("2")).isEqualTo("1,2");
        assertThat(r.actualPages("2,3")).isEqualTo("1,2,3");
        assertThat(r.actualPages("1")).isEqualTo("1");
        assertThat(r.actualPages("9")).isEqualTo("9"); // 없는 쪽은 그대로(근거 검사가 따로 잡는다)
        assertThat(r.actualPages("")).isEmpty();
    }
}
