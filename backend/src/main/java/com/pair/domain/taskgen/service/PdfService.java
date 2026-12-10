package com.pair.domain.taskgen.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.springframework.stereotype.Component;

/**
 * AI 가 쓴 쪽별 글로 PDF 를 만든다 (PDFBox).
 * 한글 글꼴은 Pretendard(resources/fonts, OFL).
 */
@Component
public class PdfService {

    /** bytes: PDF 파일, pageTexts: PDF 쪽마다 들어간 글(document_pages 에 그대로 넣는다) */
    public record Result(byte[] bytes, List<String> pageTexts, List<List<Integer>> sectionPages) {

        private Object[] parts() {
            return new Object[] {bytes, pageTexts, sectionPages};
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Result other && java.util.Arrays.deepEquals(parts(), other.parts());
        }

        @Override
        public int hashCode() {
            return java.util.Arrays.deepHashCode(parts());
        }

        @Override
        public String toString() {
            return "Result[bytes=" + (bytes == null ? 0 : bytes.length) + ", pages=" + (pageTexts == null ? 0 : pageTexts.size()) + "]";
        }

        /** 섹션과 PDF 쪽이 일대일인 결과 */
        public Result(byte[] bytes, List<String> pageTexts) {
            this(bytes, pageTexts, java.util.stream.IntStream.rangeClosed(1, pageTexts.size()).mapToObj(i -> List.of(i)).toList());
        }

        /**
         * AI 가 센 쪽 번호("1", "1,2")를 실제 PDF 쪽 번호로 바꾼다(문항 근거·document_pages 가 같은 번호를 쓰게). 읽을 수 없으면 그대로 둔다.
         * 섹션이 PDF 쪽 둘에 걸쳐 찍혔으면 두 쪽 모두 근거로 적는다
         */
        public String actualPages(String aiPages) {
            if (aiPages == null || aiPages.isBlank()) return aiPages;
            java.util.TreeSet<Integer> out = new java.util.TreeSet<>();
            for (String token : aiPages.split("[,\\s]+")) {
                if (token.isEmpty()) continue;
                try {
                    int n = Integer.parseInt(token.strip());
                    if (n < 1 || n > sectionPages.size()) return aiPages;
                    out.addAll(sectionPages.get(n - 1));
                } catch (NumberFormatException e) {
                    return aiPages;
                }
            }
            return out.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        }
    }

    private static final PDRectangle SIZE = PDRectangle.A4;
    private static final float MARGIN = 56f;
    private static final float BODY = 11f;
    private static final float TITLE = 16f;
    private static final float LEADING = 17f;

    /** title 은 첫 쪽 맨 위에 굵게 쓴다 */
    public Result make(String title, List<String> pages) {
        if (PdfMarkdownService.isMarkdown(pages)) return new PdfHtmlService().make(title, pages);
        return makePlain(title, pages);
    }

    private Result makePlain(String title, List<String> pages) {
        try (PDDocument doc = new PDDocument()) {
            PDFont regular = font(doc, "Regular");
            PDFont bold = font(doc, "Bold");
            float width = SIZE.getWidth() - MARGIN * 2;
            List<String> texts = new ArrayList<>();
            List<List<Integer>> sections = new ArrayList<>();
            for (int i = 0; i < pages.size(); i++) {
                List<Integer> mine = new ArrayList<>();
                List<String> lines = wrap(clean(pages.get(i)), regular, width);
                int p = 0;
                int idx = 0;
                boolean first = i == 0;
                do {
                    PDPage page = new PDPage(SIZE);
                    doc.addPage(page);
                    float y = SIZE.getHeight() - MARGIN;
                    StringBuilder text = new StringBuilder();
                    try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                        if (first && p == 0) {
                            cs.beginText();
                            cs.setFont(bold, TITLE);
                            cs.newLineAtOffset(MARGIN, y - TITLE);
                            cs.showText(clean(title));
                            cs.endText();
                            y -= TITLE + LEADING;
                        }
                        cs.beginText();
                        cs.setFont(regular, BODY);
                        cs.newLineAtOffset(MARGIN, y - BODY);
                        float cur = y - BODY;
                        while (idx < lines.size() && cur >= MARGIN) {
                            String line = lines.get(idx++);
                            if (!line.isEmpty()) cs.showText(line);
                            cs.newLineAtOffset(0, -LEADING);
                            cur -= LEADING;
                            if (!text.isEmpty()) text.append('\n');
                            text.append(line);
                        }
                        cs.endText();
                    }
                    texts.add(text.toString());
                    mine.add(texts.size());
                    p++;
                } while (idx < lines.size());
                sections.add(mine);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return new Result(out.toByteArray(), texts, sections);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 글꼴 파일(약 2.6MB)은 한 번만 읽어 둔다. PDFBox 글꼴 객체(PDType0Font)는 문서에 묶여 있어
     * 문서마다 새로 load 해야 하므로, 재사용하는 것은 파일 바이트뿐이다.
     */
    private static final Map<String, byte[]> FONT_BYTES = new ConcurrentHashMap<>();

    private static PDFont font(PDDocument doc, String weight) throws IOException {
        byte[] bytes = FONT_BYTES.get(weight);
        if (bytes == null) {
            try (InputStream in = PdfService.class.getResourceAsStream("/fonts/Pretendard-" + weight + ".ttf")) {
                if (in == null) throw new IllegalStateException("글꼴 파일을 찾지 못했습니다: Pretendard-" + weight + ".ttf");
                bytes = in.readAllBytes();
            }
            FONT_BYTES.put(weight, bytes);
        }
        return PDType0Font.load(doc, new ByteArrayInputStream(bytes));
    }

    /** 줄바꿈 기호를 맞추고 탭을 공백으로, 나머지 제어 문자는 뺀다 */
    private static String clean(String s) {
        return s.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ").replaceAll("[\\p{Cntrl}&&[^\n]]", "");
    }

    /** 너비를 넘으면 공백에서, 공백이 없으면 글자 단위로 줄을 바꾼다 */
    private static List<String> wrap(String text, PDFont font, float width) throws IOException {
        List<String> out = new ArrayList<>();
        for (String para : text.split("\n", -1)) {
            if (para.isEmpty()) {
                out.add("");
                continue;
            }
            StringBuilder line = new StringBuilder();
            int lastSpace = -1;
            for (int i = 0; i < para.length(); i++) {
                char c = para.charAt(i);
                line.append(c);
                if (c == ' ') lastSpace = line.length() - 1;
                if (font.getStringWidth(line.toString()) / 1000f * BODY > width && line.length() > 1) {
                    int cut = lastSpace > 0 ? lastSpace : line.length() - 1;
                    out.add(line.substring(0, cut).stripTrailing());
                    String rest = line.substring(lastSpace > 0 ? cut + 1 : cut);
                    line = new StringBuilder(rest);
                    lastSpace = -1;
                }
            }
            out.add(line.toString().stripTrailing());
        }
        return out;
    }
}
