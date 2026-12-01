package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * 문서 종류별 샘플을 찍어 PDFBox 좌표로 확인한다: 표 오른쪽 끝이 내용 폭 안, 결재란과 머리 표가 겹치지 않음, 머리 표에 빈칸 없음, 쪽 번호와 섹션 매핑.
 * 환경변수 PDF_SAMPLES_DIR 가 있으면 그 폴더에 샘플 PDF 와 PNG(80dpi)를 저장한다.
 */
@Tag("slow")
class PdfLayoutTest {

    private static final float PAGE_W = 595.28f;
    private static final float SIDE = 18f * 72f / 25.4f; // 내용 폭 안쪽 여백
    private static final String NL = String.valueOf((char) 10);
    private static final String COMPANY = "한빛상사";

    private final PdfService maker = new PdfService();

    // ----- 샘플 -----

    private static Map<String, List<String>> samples() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put("회의록", DocKindService.withHead("회의록", "자료/주간 정산 회의록.pdf", List.of(
                "작성일: 2026-04-12" + NL + "작성 부서: 재무팀" + NL + "작성자: 김서연 대리" + NL + "일시: 2026-04-12 14:00" + NL + "장소: 3층 회의실" + NL + "참석자: 김서연 재무팀, 박도현 총무팀, 이수진 영업팀" + NL + "보안 등급: 대외비" + NL + NL
                        + "## 1. 안건" + NL + "- 4월 대행사 정산 기준 확인" + NL + "- 차량 유지비 처리 일정",
                "## 2. 논의 내용" + NL + "- 박도현 총무팀: 4월 차량 정비는 3건이 접수되어 2건을 4월 12일에 처리했다." + NL + "- 이수진 영업팀: 대행사 청구서는 4월 20일에 도착했다." + NL + "- 김서연 재무팀: 정산 마감일은 4월 30일이다.",
                "## 3. 결정 사항" + NL + "- 정산은 4월 마감일 이전에 한 번에 처리한다." + NL + NL + "## 4. 후속 조치" + NL + "| 조치 | 담당 | 기한 |" + NL + "|---|---|---|" + NL
                        + "| 청구서 대조 | 김서연 | 2026-04-20 |" + NL + "| 정비 내역 확인 | 박도현 | 2026-04-22 |" + NL + "| 지급 요청 | 이수진 | 2026-04-30 |"), COMPANY));
        m.put("보고서", DocKindService.withHead("보고서", "자료/생활용품 프로모션 결과 보고.pdf", List.of(
                "작성일: 2026-05-02" + NL + "작성 부서: 마케팅팀" + NL + "작성자: 이도현 과장" + NL + "제목: 5월 프로모션 결과 보고" + NL + "보안 등급: 대외비" + NL + NL
                        + "## 1. 요약" + NL + "5월 프로모션 집행 결과를 정리한 문서이다." + NL + NL + "## 2. 배경" + NL + "분기 초에 대행사와 집행 계획을 합의했다.",
                "## 3. 현황" + NL + "집행 기간은 2026-04-01부터 2026-04-30까지였고, 대행사 청구액은 104,000원이었다." + NL + NL + "| 항목 | 상태 | 담당 | 기한 |" + NL + "|---|---|---|---|" + NL
                        + "| 광고 집행 | 완료 | 이도현 | 2026-04-30 |" + NL + "| 청구서 접수 | 완료 | 박서연 | 2026-05-02 |" + NL + "| 대조 | 진행 | 최민수 | 2026-05-10 |" + NL + NL
                        + "## 4. 검토·분석" + NL + "- 청구서와 집행 기록을 대조했다(확인자 최민수)." + NL + "- 집행 계획서의 단가를 확인했다.",
                "## 5. 건의" + NL + "- 최민수는 5월 10일까지 대조를 마친다."), COMPANY));
        m.put("정산서", DocKindService.withHead("정산·대조서", "자료/4월 대행사 정산 내역.pdf", List.of(
                "작성일: 2026-04-30" + NL + "작성 부서: 재무팀" + NL + "작성자: 정지원 주임" + NL + "보안 등급: 대외비" + NL + NL
                        + "## 1. 정산 개요" + NL + "2026-04-01부터 2026-04-30까지 대행사 집행분을 정산한다.",
                "## 2. 정산 내역" + NL + "| 번호 | 항목 | 수량 | 금액 | 상태 |" + NL + "|---|---|---|---|---|" + NL + "| 1 | 배너 광고 | 12건 | 104,000원 | 완료 |" + NL + "| 2 | 검색 광고 | 8건 | 1,250,000원 | 완료 |" + NL + "| 3 | 영상 광고 | 3건 | 3,400,000원 | 보류 |" + NL + "| 4 | 제작비 | 1건 | 500,000원 | 완료 |" + NL
                        + "| 5 | 대행 수수료 | 1건 | 280,000원 | 완료 |" + NL + "| 6 | 부가세 | 1건 | 553,400원 | 완료 |" + NL + NL
                        + "## 3. 차이·특이사항" + NL + "- 영상 광고 3건은 4월 25일에 집행 확인이 보류되었다." + NL + NL + "## 4. 확인" + NL + "- 담당 정지원, 검토 한민수, 확인일 2026-04-30"), COMPANY));
        m.put("공문", DocKindService.withHead("공문", "자료/차량 운행 안내 공문.pdf", List.of(
                "작성일: 2026-06-03" + NL + "작성 부서: 총무팀" + NL + "작성자: 박도현 과장" + NL + "수신: 전 부서" + NL + "참조: 재무팀" + NL + "제목: 6월 사내 차량 운행 일정 안내" + NL + "보안 등급: 사내용" + NL + NL
                        + "## 내용" + NL + "1. 6월 1일부터 사내 차량 운행 기록은 총무팀이 월말에 취합한다." + NL + "2. 정비가 필요한 차량은 6월 10일까지 신청한다." + NL + "3. 신청 내용은 정비 일정 확정 후 개별 안내한다.",
                "## 붙임" + NL + "붙임 1. 차량 정비 신청서 1부"), COMPANY));
        m.put("메일", DocKindService.withHead("메일", "자료/협의 메일.pdf", List.of(
                "보낸 사람: 박도현 총무팀 과장" + NL + "받는 사람: 김서연 재무팀 대리" + NL + "참조: 이수진 영업팀 주임" + NL + "보낸 날짜: 2026-04-12" + NL + "제목: 4월 차량 정비비 정산 일정 협의" + NL + NL
                        + "안녕하세요, 총무팀 박도현입니다." + NL + NL + "1. 4월 정비 접수는 3건이고 2건을 4월 12일에 처리했습니다." + NL + "2. 나머지 1건은 부품이 도착하는 4월 18일에 처리합니다." + NL + NL
                        + "| 항목 | 처리일 | 상태 |" + NL + "|---|---|---|" + NL + "| 엔진 점검 | 2026-04-12 | 완료 |" + NL + "| 타이어 교체 | 2026-04-12 | 완료 |" + NL + "| 브레이크 | 2026-04-18 | 예정 |" + NL + NL
                        + "이상입니다. 박도현 드림"), COMPANY));
        return m;
    }

    // ----- 좌표 읽기 -----

    /** 쪽마다 그려진 선·사각형의 가장 오른쪽 x */
    private static final class Extent extends PDFGraphicsStreamEngine {
        float maxX = 0, minX = Float.MAX_VALUE;
        Extent(PDPage page) { super(page); }
        /** 본문 영역(머리말·바닥글 선 제외)의 점만 센다 */
        private void at(float x, float y) { if (y < 765f && y > 60f) { maxX = Math.max(maxX, x); minX = Math.min(minX, x); } }
        @Override public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) { for (var p : List.of(p0, p1, p2, p3)) at((float) p.getX(), (float) p.getY()); }
        @Override public void drawImage(PDImage pdImage) {}
        @Override public void clip(int windingRule) {}
        @Override public void moveTo(float x, float y) { at(x, y); }
        @Override public void lineTo(float x, float y) { at(x, y); }
        @Override public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) { at(x3, y3); }
        @Override public Point2D getCurrentPoint() { return new Point2D.Float(); }
        @Override public void closePath() {}
        @Override public void endPath() {}
        @Override public void strokePath() {}
        @Override public void fillPath(int windingRule) {}
        @Override public void fillAndStrokePath(int windingRule) {}
        @Override public void shadingFill(org.apache.pdfbox.cos.COSName shadingName) {}
    }

    private record Word(String text, float x, float right, float y) {}

    private static List<Word> words(PDDocument doc, int page) throws IOException {
        List<Word> out = new ArrayList<>();
        PDFTextStripper s = new PDFTextStripper() {
            @Override
            protected void writeString(String text, List<TextPosition> ps) {
                if (ps.isEmpty()) return;
                TextPosition a = ps.getFirst(), z = ps.getLast();
                out.add(new Word(text.strip(), a.getXDirAdj(), z.getXDirAdj() + z.getWidthDirAdj(), a.getYDirAdj()));
            }
        };
        s.setStartPage(page);
        s.setEndPage(page);
        s.getText(doc);
        return out;
    }

    // ----- 검사 -----

    @Test
    @DisplayName("종류마다 샘플을 찍는다: 표·글이 내용 폭 안, 결재란과 머리 표 안 겹침, 쪽 번호와 섹션 매핑")
    void layoutOfEveryKind() throws Exception {
        String dir = System.getenv("PDF_SAMPLES_DIR");
        for (var e : samples().entrySet()) {
            String name = e.getKey();
            var r = maker.make(BizTitle.of(name), e.getValue());
            try (PDDocument doc = Loader.loadPDF(r.bytes())) {
                // 1) 그려진 선·글이 모두 내용 폭 안(오른쪽 끝이 여백 밖으로 나가 잘리지 않음)
                for (int p = 0; p < doc.getNumberOfPages(); p++) {
                    Extent ex = new Extent(doc.getPage(p));
                    ex.processPage(doc.getPage(p));
                    assertThat(ex.maxX).as(name + " " + (p + 1) + "쪽 선 오른쪽 끝").isLessThanOrEqualTo(PAGE_W - SIDE - 0.5f); // 오른쪽 테두리가 여백 경계에 걸려 잘리지 않게 안쪽에 있다
                    assertThat(ex.minX).as(name + " " + (p + 1) + "쪽 선 왼쪽 끝").isGreaterThanOrEqualTo(SIDE - 1f);
                    for (Word w : words(doc, p + 1)) assertThat(w.right()).as(name + " 글 '" + w.text() + "'").isLessThanOrEqualTo(PAGE_W - SIDE + 1f);
                }
                // 2) 결재란(보고서·공문)은 머리 표(작성일 칸)보다 위, 제목과 같은 줄
                if (name.equals("보고서") || name.equals("공문")) {
                    List<Word> w = words(doc, 1);
                    double approvalBottom = w.stream().filter(x -> x.text().contains("임원")).mapToDouble(Word::y).max().orElseThrow();
                    double metaTop = w.stream().filter(x -> x.text().contains("작성일")).mapToDouble(Word::y).min().orElseThrow();
                    assertThat(approvalBottom).as(name + " 결재란 글 y 가 머리 표 글 y 보다 위").isLessThan(metaTop - 20f);
                    double titleY = w.stream().filter(x -> x.text().contains("프로모션") || x.text().contains("사내")).mapToDouble(Word::y).min().orElse(approvalBottom);
                    assertThat(Math.abs(titleY - approvalBottom)).as(name + " 제목과 결재란이 같은 줄").isLessThan(60f);
                }
                // 3) 쪽 번호와 섹션 매핑: 섹션은 이어지고, 첫 섹션은 1쪽에서 시작하고, 마지막 섹션은 마지막 쪽에서 끝난다
                int pages = doc.getNumberOfPages();
                assertThat(r.pageTexts()).as(name).hasSize(pages);
                var sec = r.sectionPages();
                assertThat(sec).hasSize(e.getValue().size());
                assertThat(sec.getFirst().getFirst()).isEqualTo(1);
                assertThat(sec.getLast().getLast()).isEqualTo(pages);
                for (int i = 1; i < sec.size(); i++) {
                    assertThat(sec.get(i).getFirst()).as(name + " 섹션 " + (i + 1) + " 시작").isBetween(sec.get(i - 1).getLast(), sec.get(i - 1).getLast() + 1);
                }
                // 4) 섹션의 소제목 글이 매핑된 쪽의 글에 실제로 있다
                for (int i = 0; i < e.getValue().size(); i++) {
                    for (String h : PdfMarkdownService.headings(e.getValue().get(i))) {
                        String head = h.replaceAll("^[\\d.\\s]+", "");
                        boolean found = sec.get(i).stream().anyMatch(pg -> r.pageTexts().get(pg - 1).contains(head));
                        assertThat(found).as(name + " 소제목 '" + h + "' 가 쪽 " + sec.get(i) + " 에 있다").isTrue();
                    }
                }
                if (dir != null) save(name, r.bytes(), doc, dir);
            }
        }
    }

    @Test
    @DisplayName("머리 표에 빈칸이 없다: 항목이 홀수여도, 메일도")
    void metaTableHasNoEmptyCells() {
        for (var e : samples().entrySet()) {
            var parsed = PdfMarkdownService.parse(e.getValue());
            String html = e.getKey().equals("메일") ? PdfHtmlService.mailTable(parsed.meta()) : PdfHtmlService.metaTable(parsed.meta());
            assertThat(html).as(e.getKey()).doesNotContain("<th></th>").doesNotContain("<td></td>");
        }
        // 항목 3개(홀수)
        String html = PdfHtmlService.metaTable(new LinkedHashMap<>(Map.of("작성일", "2026-04-12")));
        assertThat(html).contains("colspan=\"3\"");
    }

    @Test
    @DisplayName("메일 머리 표는 보낸 사람·받는 사람·참조·보낸 날짜·제목 순서")
    void mailHeadOrder() {
        var html = PdfHtmlService.mailTable(PdfMarkdownService.parse(samples().get("메일")).meta());
        assertThat(html.indexOf("보낸 사람")).isLessThan(html.indexOf("받는 사람"));
        assertThat(html.indexOf("받는 사람")).isLessThan(html.indexOf("참조"));
        assertThat(html.indexOf("참조")).isLessThan(html.indexOf("보낸 날짜"));
        assertThat(html.indexOf("보낸 날짜")).isLessThan(html.indexOf("제목"));
    }

    @Test
    @DisplayName("메일 안의 두 번째 머리 정보(답장)는 글 줄이 아니라 메일 머리 표로 찍히고 앞에 구분선, '문서 종류:' 줄은 찍지 않는다")
    void secondMailHeaderIsATableWithSeparator() throws Exception {
        List<String> pages = new ArrayList<>(samples().get("메일"));
        String reply = "문서 종류: 메일" + NL + "보낸 사람: 김서연 재무팀 대리" + NL + "받는 사람: 박도현 총무팀 과장" + NL + "보낸 날짜: 2026-04-13" + NL + "제목: RE: 4월 차량 정비비 정산 일정 협의" + NL + NL
                + "확인했습니다. 4월 18일 처리 건은 5월 정산으로 넘기겠습니다." + NL + NL + "감사합니다. 김서연 드림";
        pages.set(pages.size() - 1, pages.getLast() + NL + NL + reply);
        var parsed = PdfMarkdownService.parse(pages);
        String html = String.join("\n", parsed.pageHtml());
        assertThat(html).contains("<hr class=\"sep\"/>").contains("table class=\"meta mail\"").contains("RE: 4월 차량 정비비 정산 일정 협의");
        assertThat(html).doesNotContain("문서 종류").doesNotContain("<p>보낸 사람");
        var result = maker.make("협의 메일", pages);
        try (PDDocument doc = Loader.loadPDF(result.bytes())) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("보낸 사람").contains("RE: 4월 차량 정비비 정산 일정 협의").doesNotContain("문서 종류");
            // 답장 머리도 표 칸 두 개로 나뉘어 찍힌다: 키와 값이 같은 줄에 있어도 키 칸(왼쪽)이 값 칸보다 먼저 시작한다
            for (int p = 1; p <= doc.getNumberOfPages(); p++) {
                for (var w : words(doc, p)) if (w.text().equals("보낸")) assertThat(w.x()).isLessThan(PAGE_W / 2);
            }
        }
    }

    @Test
    @DisplayName("다른 종류 문서 중간에 머리 블록이 나와도 표로 찍는다")
    void midDocumentHeaderBlockOfOtherKinds() {
        String page = "## 1. 개요" + NL + "내용이다." + NL + NL + "문서 종류: 보고서" + NL + "작성일: 2026-05-02" + NL + "작성자: 이도현 과장" + NL + NL + "## 2. 본문" + NL + "장소: 3층 회의실";
        var parsed = PdfMarkdownService.parse(List.of(page));
        String html = parsed.pageHtml().getFirst();
        assertThat(html).contains("<hr class=\"sep\"/>").contains("<table class=\"meta\">").contains("<th>작성일</th>").doesNotContain("문서 종류");
        assertThat(html).contains("<p>장소: 3층 회의실</p>"); // 본문 한 줄은 그대로 글
    }

    private static void save(String name, byte[] pdf, PDDocument doc, String dir) throws IOException {
        Path d = Path.of(dir);
        Files.createDirectories(d);
        Files.write(d.resolve(name + ".pdf"), pdf);
        PDFRenderer renderer = new PDFRenderer(doc);
        for (int p = 0; p < doc.getNumberOfPages(); p++) {
            BufferedImage img = renderer.renderImageWithDPI(p, 80);
            ImageIO.write(img, "png", d.resolve(name + "_p" + (p + 1) + ".png").toFile());
        }
    }

    /** 샘플 제목(파일 이름에서 오는 제목 대신 종류 이름) */
    private static final class BizTitle {
        static String of(String kind) { return kind + " 샘플"; }
    }
}
