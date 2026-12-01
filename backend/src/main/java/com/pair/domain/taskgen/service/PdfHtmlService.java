package com.pair.domain.taskgen.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.springframework.stereotype.Component;

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;

/**
 * 마크다운 쪽별 글 → HTML(문서 종류별 틀) → PDF. 틀: resources/taskgen/pdf/{meeting,report,ledger,notice}.html.
 * 머리말(회사명·문서번호), 바닥글(쪽 번호·보안 등급), 보고서·공문의 결재란이 붙는다.
 * AI 가 쓴 한 쪽은 새 PDF 쪽에서 시작하고, 넘치면 다음 장으로 넘어간다.
 * 쪽별 글(pageTexts)은 완성된 PDF 에서 뽑되, 머리말·바닥글·결재란은 뺀다.
 */
@Component
public class PdfHtmlService {

    // A4 여백 (mm) 과 머리말·바닥글 영역 (pt) — 글을 뽑을 때 이 영역 안의 글은 버린다
    private static final float TOP_MM = 22f;
    private static final float BOTTOM_MM = 20f;
    private static final float SIDE_MM = 18f;
    private static final float TOP_PT = TOP_MM * 72f / 25.4f - 4f;
    private static final float BOTTOM_PT = BOTTOM_MM * 72f / 25.4f - 3f;
    private static final float PAGE_H = 841.89f;
    private static final Set<String> APPROVAL_WORDS = Set.of("결재", "담당", "검토", "승인", "팀장", "임원", "작성", "부서장");

    private static final Map<String, String> RES = new ConcurrentHashMap<>();
    private static final Map<String, byte[]> FONT_BYTES = new ConcurrentHashMap<>();

    public PdfService.Result make(String title, List<String> pages) {
        // 글꼴에 없는 글자(이모지 등)는 IllegalArgumentException
        checkGlyphs(title);
        for (String p : pages) checkGlyphs(p);

        PdfMarkdownService.Parsed parsed = PdfMarkdownService.parse(pages);
        Map<String, String> meta = parsed.meta();
        String kind = kindOf(meta.get("문서 종류"));
        int n = parsed.pageHtml().size();
        byte[] bytes = render(html(title, kind, meta, parsed, 0, n));
        List<String> stripped = pageTextsOf(bytes);
        // 쪽별 글(document_pages, RAG)은 원문에서 만든다: 표는 파이프 행 그대로. 넘쳐서 쪽이 늘면 실제 PDF 쪽 경계에 맞춰 나눈다
        List<String> source = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String t = PdfMarkdownService.ragText(pages.get(i));
            if (i == 0 && !parsed.hasTitleHeading()) t = meta.getOrDefault("제목", title) + "\n" + t;
            source.add(t);
        }
        if (stripped.size() == n) return new PdfService.Result(bytes, source);
        List<Integer> counts = new ArrayList<>(); // AI 쪽마다 PDF 쪽 수
        int sum = 0;
        for (int i = 0; i < n; i++) {
            int c = i == 0 ? pdfPages(render(html(title, kind, meta, parsed, 0, 1))) : pdfPages(render(html(title, kind, meta, parsed, i, i + 1)));
            counts.add(c);
            sum += c;
        }
        if (sum != stripped.size()) return new PdfService.Result(bytes, stripped); // 쪽 경계를 못 맞추면 PDF 에서 뽑은 글로 대신
        List<String> texts = new ArrayList<>();
        int at = 0;
        for (int i = 0; i < n; i++) {
            texts.addAll(splitByPages(source.get(i), stripped.subList(at, at + counts.get(i))));
            at += counts.get(i);
        }
        return new PdfService.Result(bytes, texts);
    }

    private static String html(String title, String kind, Map<String, String> meta, PdfMarkdownService.Parsed parsed, int from, int to) {
        return resource(kind + ".html")
                .replace("{{PAGE_RULES}}", pageRules(meta))
                .replace("{{COMMON_CSS}}", resource("common.css"))
                .replace("{{BODY}}", body(title, kind, parsed, from, to));
    }

    private static byte[] render(String html) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            PdfRendererBuilder b = new PdfRendererBuilder();
            b.useFastMode();
            b.useFont(() -> new ByteArrayInputStream(fontBytes("Regular")), "Pretendard", 400, BaseRendererBuilder.FontStyle.NORMAL, true);
            b.useFont(() -> new ByteArrayInputStream(fontBytes("Bold")), "Pretendard", 700, BaseRendererBuilder.FontStyle.NORMAL, true);
            b.withHtmlContent(html, null);
            b.toStream(out);
            b.run();
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("PDF 를 만들지 못했습니다: " + e.getMessage(), e);
        }
    }

    private static int pdfPages(byte[] pdf) {
        try (PDDocument d = Loader.loadPDF(pdf)) {
            return d.getNumberOfPages();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 원문 줄을 PDF 쪽마다 들어간 글자 비율대로 나눈다. 표 줄은 쪼개지 않고, 표가 쪽을 넘어가면 다음 쪽 맨 앞에 머리 행을 다시 붙인다 */
    static List<String> splitByPages(String source, List<String> pdfPageTexts) {
        int k = pdfPageTexts.size();
        if (k <= 1) return List.of(source);
        String[] lines = source.split("\n", -1);
        long[] w = new long[lines.length];
        long total = 0;
        for (int i = 0; i < lines.length; i++) { w[i] = lines[i].replaceAll("[\\s|]", "").length(); total += w[i]; }
        long pdfTotal = 0;
        for (String t : pdfPageTexts) pdfTotal += t.replaceAll("\\s", "").length();
        List<String> out = new ArrayList<>();
        int idx = 0;
        long done = 0, cum = 0;
        String header = null; // 지금 이어지는 표의 머리 행
        for (int p = 0; p < k; p++) {
            cum += pdfPageTexts.get(p).replaceAll("\\s", "").length();
            long goal = p == k - 1 ? total : Math.round((double) total * cum / Math.max(1, pdfTotal));
            StringBuilder sb = new StringBuilder();
            if (p > 0 && header != null && idx > 0 && idx < lines.length && lines[idx].startsWith("|") && lines[idx - 1].startsWith("|")) sb.append(header).append('\n');
            int startIdx = idx;
            while (idx < lines.length && (p == k - 1 || done < goal)) {
                sb.append(lines[idx]).append('\n');
                done += w[idx];
                if (lines[idx].startsWith("|") && (idx == 0 || !lines[idx - 1].startsWith("|"))) header = lines[idx];
                if (!lines[idx].startsWith("|")) header = null;
                idx++;
            }
            if (idx == startIdx && p < k - 1 && idx < lines.length) { sb.append(lines[idx++]).append('\n'); }
            out.add(sb.toString().strip());
        }
        return out;
    }

    // ----- 틀 고르기 -----

    static String kindOf(String type) {
        if (type == null) return "report";
        if (type.contains("회의")) return "meeting";
        if (type.contains("정산") || type.contains("대조") || type.contains("명세") || type.contains("내역") || type.contains("대장")) return "ledger";
        if (type.contains("공문") || type.contains("안내") || type.contains("통보") || type.contains("공고")) return "notice";
        return "report";
    }

    private static String pageRules(Map<String, String> meta) {
        String company = meta.getOrDefault("회사명", "");
        String no = meta.getOrDefault("문서번호", "");
        String left = (company + (company.isEmpty() || no.isEmpty() ? "" : "  ·  ") + (no.isEmpty() ? "" : "문서번호 " + no)).strip();
        String sec = meta.getOrDefault("보안 등급", "");
        String right = meta.getOrDefault("문서 종류", "");
        String top = "font-family: 'Pretendard'; font-size: 8pt; color: #52606d; vertical-align: bottom; padding-bottom: 5pt; border-bottom: 0.5pt solid #9aa5b1;";
        String bottom = "font-family: 'Pretendard'; font-size: 8pt; color: #52606d;";
        return "@page { size: A4; margin: " + TOP_MM + "mm " + SIDE_MM + "mm " + BOTTOM_MM + "mm " + SIDE_MM + "mm;\n"
                + " @top-left { content: " + css(left) + "; " + top + " }\n"
                + " @top-right { content: " + css(right) + "; " + top + " }\n"
                + " @bottom-left { content: " + css(sec.isEmpty() ? "" : "보안 등급: " + sec) + "; " + bottom + " }\n"
                + " @bottom-right { content: counter(page) \" / \" counter(pages); " + bottom + " } }";
    }

    private static String css(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\"";
    }

    private static String body(String title, String kind, PdfMarkdownService.Parsed parsed, int from, int to) {
        Map<String, String> meta = parsed.meta();
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            sb.append("<div class=\"pg").append(i > from ? " brk" : "").append("\">\n");
            if (i == 0) {
                if (kind.equals("report") || kind.equals("notice")) sb.append(approval());
                if (!parsed.hasTitleHeading()) {
                    sb.append("<h1>").append(PdfMarkdownService.esc(meta.getOrDefault("제목", title))).append("</h1>\n");
                }
                sb.append(metaTable(meta));
            }
            sb.append(parsed.pageHtml().get(i)).append("</div>\n");
        }
        return sb.toString();
    }

    private static String approval() {
        return "<table class=\"approval\"><tr><th>담당</th><th>팀장</th><th>임원</th></tr><tr><td></td><td></td><td></td></tr></table>\n";
    }

    /** 머리 정보 중 머리말에 이미 들어간 것(회사명·문서 종류·제목)은 뺀 나머지를 2열 표로 */
    private static String metaTable(Map<String, String> meta) {
        List<String[]> rows = new ArrayList<>();
        for (var e : meta.entrySet()) {
            if (Set.of("제목", "회사명", "문서 종류").contains(e.getKey())) continue;
            rows.add(new String[] {e.getKey(), e.getValue()});
        }
        if (rows.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("<table class=\"meta\">");
        for (int i = 0; i < rows.size(); i += 2) {
            sb.append("<tr>").append(cell(rows.get(i)));
            sb.append(i + 1 < rows.size() ? cell(rows.get(i + 1)) : "<th></th><td></td>").append("</tr>");
        }
        return sb.append("</table>\n").toString();
    }

    private static String cell(String[] kv) {
        return "<th>" + PdfMarkdownService.esc(kv[0]) + "</th><td>" + PdfMarkdownService.inline(kv[1]) + "</td>";
    }

    // ----- 글 뽑기 -----

    private static List<String> pageTextsOf(byte[] pdf) {
        try {
            return pageTexts(pdf);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> pageTexts(byte[] pdf) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            List<String> out = new ArrayList<>();
            for (int p = 1; p <= doc.getNumberOfPages(); p++) {
                PDFTextStripper s = new PDFTextStripper() {
                    @Override
                    protected void writeString(String text, List<TextPosition> positions) throws IOException {
                        if (!positions.isEmpty()) {
                            float y = positions.getFirst().getYDirAdj();
                            if (y < TOP_PT || y > PAGE_H - BOTTOM_PT) return; // 머리말·바닥글
                        }
                        String t = text.strip();
                        if (!t.isEmpty() && Arrays.stream(t.split("\\s+")).allMatch(APPROVAL_WORDS::contains)) return; // 결재란
                        super.writeString(text, positions);
                    }
                };
                s.setSortByPosition(true);
                s.setStartPage(p);
                s.setEndPage(p);
                out.add(s.getText(doc).replace("\r\n", "\n").strip());
            }
            return out;
        }
    }

    // ----- 자원 -----

    private static void checkGlyphs(String s) {
        if (s == null || s.isEmpty()) return;
        try (PDDocument d = new PDDocument()) {
            PDType0Font f = PDType0Font.load(d, new ByteArrayInputStream(fontBytes("Regular")));
            f.encode(s.replaceAll("[\\p{Cntrl}]", " ")); // 글꼴에 없는 글자면 IllegalArgumentException
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] fontBytes(String weight) {
        return FONT_BYTES.computeIfAbsent(weight, w -> {
            try (InputStream in = PdfHtmlService.class.getResourceAsStream("/fonts/Pretendard-" + w + ".ttf")) {
                if (in == null) throw new IllegalStateException("글꼴 파일을 찾지 못했습니다: Pretendard-" + w + ".ttf");
                return in.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static String resource(String name) {
        return RES.computeIfAbsent(name, n -> {
            try (InputStream in = PdfHtmlService.class.getResourceAsStream("/taskgen/pdf/" + n)) {
                if (in == null) throw new IllegalStateException("PDF 틀 파일을 찾지 못했습니다: " + n);
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
