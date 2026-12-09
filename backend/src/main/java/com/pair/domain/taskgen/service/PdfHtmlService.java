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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.springframework.stereotype.Component;

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;

/**
 * 마크다운 쪽별 글 → HTML(문서 종류별 틀) → PDF.
 * 틀: resources/taskgen/pdf/{meeting,report,ledger,notice}.html.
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
    private static final Set<String> APPROVAL_WORDS = Set.of("결재", "전결", "담당", "검토", "승인", "팀장", "임원", "작성", "부서장");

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
        byte[] bytes = render(html(title, kind, meta, parsed, n));
        List<String> stripped = pageTextsOf(bytes);
        int k = stripped.size();
        // AI 가 쓴 쪽은 섹션이다. PDF 에는 이어 붙여 찍고, 섹션 i 까지만 찍은 PDF 의 쪽 수가 섹션 i 가 끝나는 실제 쪽이다
        int[] ends = new int[n];
        for (int i = 0; i < n; i++) ends[i] = i == n - 1 ? k : k == 1 ? 1 : Math.min(k, pdfPages(render(html(title, kind, meta, parsed, i + 1))));
        List<List<Integer>> sections = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int to = Math.max(1, ends[i]);
            int from = Math.min(to, i == 0 ? 1 : Math.max(1, ends[i - 1]));
            List<Integer> range = new ArrayList<>();
            for (int pg = from; pg <= to; pg++) range.add(pg);
            sections.add(range);
        }
        // 쪽별 글(document_pages, RAG)은 원문에서 만든다: 표는 파이프 행 그대로. 실제 PDF 쪽 경계에 맞춰 나눈다
        StringBuilder source = new StringBuilder();
        for (int i = 0; i < n; i++) {
            String t = PdfMarkdownService.ragText(pages.get(i));
            if (i == 0 && !parsed.hasTitleHeading() && !kind.equals("mail")) t = meta.getOrDefault("제목", title) + "\n" + t;
            if (i > 0) source.append('\n');
            source.append(t);
        }
        return new PdfService.Result(bytes, splitByPages(source.toString(), stripped), sections);
    }

    private static String html(String title, String kind, Map<String, String> meta, PdfMarkdownService.Parsed parsed, int to) {
        return resource(kind + ".html")
                .replace("{{PAGE_RULES}}", pageRules(meta))
                .replace("{{COMMON_CSS}}", resource("common.css"))
                .replace("{{BODY}}", body(title, kind, parsed, to));
    }

    private static byte[] render(String html) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            PdfRendererBuilder b = new PdfRendererBuilder();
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
        String header = null;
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

    static String kindOf(String type) {
        if (type == null) return "report";
        if (type.contains("메일")) return "mail";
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
        String right = meta.getOrDefault("문서 종류", "") + (sec.isEmpty() ? "" : "  ·  보안 등급 " + sec);
        String top = "font-family: 'Pretendard'; font-size: 8pt; color: #52606d; vertical-align: bottom; padding-bottom: 5pt; border-bottom: 0.5pt solid #9aa5b1;";
        String bottom = "font-family: 'Pretendard'; font-size: 8pt; color: #52606d;";
        String info = company.isEmpty() ? "" : CompanyRosterService.address(company) + " | " + CompanyRosterService.phone(company);
        return "@page { size: A4; margin: " + TOP_MM + "mm " + SIDE_MM + "mm " + BOTTOM_MM + "mm " + SIDE_MM + "mm;\n"
                + " @top-left { content: " + css(left) + "; " + top + " }\n"
                + " @top-right { content: " + css(right) + "; " + top + " }\n"
                + " @bottom-left { content: " + css(info) + "; " + bottom + " width: 42%; }\n"
                + " @bottom-center { content: \"- \" counter(page) \" -\"; " + bottom + " text-align: center; width: 16%; }\n"
                + " @bottom-right { content: \"\"; width: 42%; } }";
    }

    private static String css(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\"";
    }

    private static String body(String title, String kind, PdfMarkdownService.Parsed parsed, int to) {
        Map<String, String> meta = parsed.meta();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < to; i++) {
            sb.append("<div class=\"pg\">\n");
            if (i == 0) {
                String heading = parsed.hasTitleHeading() || kind.equals("mail") ? "" : "<h1>" + PdfMarkdownService.escapeHtml(meta.getOrDefault("제목", title)) + "</h1>\n";
                // 제목 자리는 메일 말고 모든 종류가 같다. 결재란은 보고서·공문·정산서만, 늘 오른쪽 칸
                if (!kind.equals("mail")) sb.append(titleRow(heading, APPROVAL_KINDS.contains(kind) ? approval(meta) : ""));
                sb.append(kind.equals("mail") ? mailTable(meta) : metaTable(withoutSameDay(kind, meta)));
            }
            String pageHtml = parsed.pageHtml().get(i);
            sb.append(kind.equals("notice") ? dotDates(pageHtml) : pageHtml);
            // 공문은 본문 끝에 "끝."을 붙이고, 발신 명의·직인·시행 줄로 마친다
            if (kind.equals("notice") && i == to - 1) sb.append("<p class=\"end\">끝.</p>\n").append(closing(meta));
            sb.append("</div>\n");
        }
        return sb.toString();
    }

    private static final Set<String> APPROVAL_KINDS = Set.of("report", "notice", "ledger");

    /** 회의록은 작성일이 일시와 같은 날이면 머리 표에 한 번만 찍는다(일시만) */
    private static Map<String, String> withoutSameDay(String kind, Map<String, String> meta) {
        String date = meta.get("작성일"), when = meta.get("일시");
        if (!kind.equals("meeting") || date == null || when == null || !when.contains(date)) return meta;
        Map<String, String> m = new java.util.LinkedHashMap<>(meta);
        m.remove("작성일");
        return m;
    }

    /** 제목 줄: 제목(왼쪽 칸)과 결재란(오른쪽 칸)을 같은 줄의 두 칸 표로 둔다. 결재란이 없는 종류도 같은 두 칸 표라 제목 자리가 같다 */
    private static String titleRow(String heading, String approval) {
        return "<table class=\"titlerow\"><tr><td class=\"tt\">" + heading + "</td><td class=\"ap\">" + approval + "</td></tr></table>\n";
    }

    /** 결재란: 결재한 칸은 이름과 날짜를 빨간 도장처럼, 전결은 글자로, 아직 안 한 칸은 비운다 */
    static String approval(Map<String, String> meta) {
        List<CompanyRosterService.Stamp> stamps = CompanyRosterService.approval(meta);
        StringBuilder head = new StringBuilder("<table class=\"approval\"><tr>");
        StringBuilder sign = new StringBuilder("<tr class=\"sign\">");
        for (var st : stamps) {
            head.append("<th>").append(st.label()).append("</th>");
            if (st.delegated()) sign.append("<td class=\"deleg\">전결</td>");
            else if (st.signed()) sign.append("<td><span class=\"stamp\">").append(PdfMarkdownService.escapeHtml(st.name())).append("<br/>").append(st.date()).append("</span></td>");
            else sign.append("<td>&#160;</td>");
        }
        return head.append("</tr>").append(sign).append("</tr></table>").toString();
    }

    private static final Pattern ISO_DATE = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})");

    /** 공문 날짜는 "2026. 6. 3." 꼴 */
    static String dotDates(String html) {
        return ISO_DATE.matcher(html).replaceAll(m -> dotDate(m.group(1), m.group(2), m.group(3)));
    }

    private static String dotDate(String y, String m, String d) {
        return y + ". " + Integer.parseInt(m) + ". " + Integer.parseInt(d) + ".";
    }

    /** 공문 끝: 발신 명의(회사 대표이사)와 직인 자리, 시행 줄("시행 총무-2026-3116 (2026. 6. 3.)") */
    private static String closing(Map<String, String> meta) {
        String company = meta.getOrDefault("회사명", "");
        String no = meta.getOrDefault("문서번호", "");
        Matcher d = ISO_DATE.matcher(meta.getOrDefault("작성일", ""));
        String date = d.find() ? dotDate(d.group(1), d.group(2), d.group(3)) : "";
        int half = (company.length() + 1) / 2;
        String seal = PdfMarkdownService.escapeHtml(company.substring(0, half)) + "<br/>" + PdfMarkdownService.escapeHtml(company.substring(half));
        return "<div class=\"closing\"><p class=\"sender\"><span class=\"issuer\">" + PdfMarkdownService.escapeHtml(company) + " 대표이사</span><span class=\"seal\">" + seal + "</span></p>\n"
                + "<p class=\"enf\">시행 " + PdfMarkdownService.escapeHtml(no) + (date.isEmpty() ? "" : " (" + date + ")") + "</p></div>\n";
    }

    /** 머리 정보 중 머리말에 이미 들어간 것(회사명·문서 종류)과 제목은 뺀 나머지를 4열 표로. 개수가 홀수면 마지막 값 칸을 넓혀 빈칸이 없게 한다 */
    static String metaTable(Map<String, String> meta) {
        List<String[]> rows = new ArrayList<>();
        for (var e : meta.entrySet()) {
            if (Set.of("제목", "회사명", "문서 종류", CompanyRosterService.LEAD_KEY).contains(e.getKey())) continue;
            rows.add(new String[] {e.getKey(), e.getValue()});
        }
        if (rows.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("<table class=\"meta\">");
        for (int i = 0; i < rows.size(); i += 2) {
            sb.append("<tr>");
            if (i + 1 < rows.size()) sb.append(cell(rows.get(i), 1)).append(cell(rows.get(i + 1), 1));
            else sb.append(cell(rows.get(i), 3));
            sb.append("</tr>");
        }
        return sb.append("</table>\n").toString();
    }

    /** 메일 머리: 보낸 사람, 받는 사람, 참조, 보낸 날짜, 제목을 한 줄씩 표로 */
    static String mailTable(Map<String, String> meta) {
        StringBuilder sb = new StringBuilder("<table class=\"meta mail\">");
        for (String k : List.of("보낸 사람", "받는 사람", "참조", "보낸 날짜", "제목")) {
            if (meta.containsKey(k)) sb.append("<tr>").append(cell(new String[] {k, meta.get(k)}, 1)).append("</tr>");
        }
        return sb.append("</table>\n").toString();
    }

    /**
     * 글 중간에 나온 머리 정보 블록(메일 답장 등): 앞에 구분선을 긋고, 메일이면 메일 머리 표, 아니면 머리 정보 표로 찍는다.
     * "문서 종류:" 줄은 찍지 않는다
     */
    static String midMeta(Map<String, String> meta) {
        Map<String, String> m = new java.util.LinkedHashMap<>(meta);
        m.remove("문서 종류");
        if (m.isEmpty()) return "";
        boolean mail = m.containsKey("보낸 사람") || m.containsKey("받는 사람") || "메일".equals(kindName(meta));
        String table;
        if (mail) {
            table = mailTable(m);
        } else {
            StringBuilder sb = new StringBuilder("<table class=\"meta\">");
            for (var e : m.entrySet()) sb.append("<tr>").append(cell(new String[] {e.getKey(), e.getValue()}, 1)).append("</tr>");
            table = sb.append("</table>\n").toString();
        }
        return "<hr class=\"sep\"/>\n" + table;
    }

    private static String kindName(Map<String, String> meta) {
        String t = meta.get("문서 종류");
        return t != null && t.contains("메일") ? "메일" : "";
    }

    private static String cell(String[] kv, int span) {
        return "<th>" + PdfMarkdownService.escapeHtml(kv[0]) + "</th><td" + (span > 1 ? " colspan=\"" + span + "\"" : "") + ">" + PdfMarkdownService.inline(kv[1]) + "</td>";
    }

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
                            if (y < TOP_PT || y > PAGE_H - BOTTOM_PT) return;
                        }
                        String t = text.strip();
                        if (!t.isEmpty() && Arrays.stream(t.split("\\s+")).allMatch(APPROVAL_WORDS::contains)) return;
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

    private static void checkGlyphs(String s) {
        if (s == null || s.isEmpty()) return;
        try (PDDocument d = new PDDocument()) {
            PDType0Font f = PDType0Font.load(d, new ByteArrayInputStream(fontBytes("Regular")));
            f.encode(s.replaceAll("\\p{Cntrl}", " ")); // 글꼴에 없는 글자면 IllegalArgumentException
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 글꼴 글자표에 없어 PDF 를 만들 수 없는 글자들(한자뿐 아니라 원문자, 화살표, 이모지도). 없으면 빈 집합.
     * 글 전체를 한 번에 인코딩해 보고 실패할 때만 글자마다 확인한다
     */
    public static Set<String> unsupportedChars(String s) {
        Set<String> out = new java.util.LinkedHashSet<>();
        if (s == null || s.isEmpty()) return out;
        String text = s.replaceAll("\\p{Cntrl}", " ");
        try (PDDocument d = new PDDocument()) {
            PDType0Font f = PDType0Font.load(d, new ByteArrayInputStream(fontBytes("Regular")));
            try {
                f.encode(text);
                return out;
            } catch (IllegalArgumentException whole) {
                for (int cp : text.codePoints().distinct().toArray()) {
                    String ch = new String(Character.toChars(cp));
                    try {
                        f.encode(ch);
                    } catch (IllegalArgumentException one) {
                        out.add(ch);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    /** 글꼴에 없는 글자를 공백으로 바꾼 글(저장 때 PDF 가 못 만들어져 작업이 죽지 않게 하는 마지막 안전망) */
    public static String withoutUnsupported(String s) {
        Set<String> bad = unsupportedChars(s);
        String out = s;
        for (String ch : bad) out = out.replace(ch, " ");
        return out;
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
