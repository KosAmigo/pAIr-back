package com.pair.domain.taskgen.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 쪽별 글의 제한된 마크다운을 읽는다. 허용: # / ## 소제목, - 목록, | 표 |, **굵게**,
 * 첫 쪽 맨 앞의 머리 정보 블록(문서 종류: 보고서 같은 "키: 값" 줄). 그 밖의 문법은 일반 글이다.
 * plain() 은 기호를 걷어 낸 일반 글을 돌려준다 (검사·글자 수 예산이 기호 때문에 부풀지 않게).
 */
public final class PdfMarkdownService {

    private PdfMarkdownService() {}

    /** 머리 정보 블록에서 인정하는 키 */
    static final List<String> META_KEYS = List.of("문서 종류", "회사명", "문서번호", "작성일", "작성 부서", "작성자", "보안 등급", "수신", "참조", "제목", "일시", "장소", "참석자", "보낸 사람", "받는 사람", "보낸 날짜", CompanyRosterService.LEAD_KEY);

    private static final Pattern HEADING = Pattern.compile("^(#{1,2})\\s+(.+)$");
    private static final Pattern BULLET = Pattern.compile("^-\\s+(.+)$");
    private static final Pattern BOLD = Pattern.compile("\\*\\*(.+?)\\*\\*");
    private static final Pattern SEPARATOR = Pattern.compile("^\\|?\\s*:?-{2,}:?\\s*(?:\\|\\s*:?-{2,}:?\\s*)*+\\|?$");
    private static final Pattern SUB_ITEM = Pattern.compile("^[가-하]\\.\\s");

    /** 읽은 결과: 머리 정보 + 쪽별 HTML 조각 */
    public record Parsed(Map<String, String> meta, List<String> pageHtml, boolean hasTitleHeading) {}

    /** 마크다운 표시가 하나라도 있는지 (없으면 옛 방식으로 찍는다) */
    public static boolean isMarkdown(List<String> pages) {
        if (pages.isEmpty()) return false;
        if (!metaOf(lines(pages.getFirst())).isEmpty()) return true;
        for (String p : pages) {
            for (String l : lines(p)) {
                String t = l.strip();
                if (HEADING.matcher(t).matches() || t.startsWith("|") || BOLD.matcher(t).find()) return true;
            }
        }
        return false;
    }

    public static Parsed parse(List<String> pages) {
        Map<String, String> meta = metaOf(lines(pages.getFirst()));
        List<String> html = new ArrayList<>();
        boolean title = false;
        int[] section = {0}; // 소제목(##) 번호는 코드가 1부터 차례로 붙인다(종류마다 번호 규칙이 달라지지 않게)
        for (int i = 0; i < pages.size(); i++) {
            List<String> ls = lines(pages.get(i));
            if (i == 0) {
                ls = ls.subList(metaLineCount(ls), ls.size());
                for (String l : ls) if (l.strip().matches("^#\\s+.+")) { title = true; break; }
            }
            html.add(toHtml(ls, section));
        }
        return new Parsed(meta, html, title);
    }

    /** # / ## 소제목 글(기호 뺀 것) 목록 */
    public static List<String> headings(String page) {
        List<String> out = new ArrayList<>();
        for (String l : lines(page == null ? "" : page)) {
            Matcher h = HEADING.matcher(l.strip());
            if (h.matches()) out.add(h.group(2).replace("**", "").strip());
        }
        return out;
    }

    /**
     * 같은 글의 ## 소제목이 앞에서 이미 나왔으면 그 소제목 줄만 뺀다(내용은 앞 소제목 아래로 이어진다).
     * 문서 안 섹션을 쪽으로 잇는 과정에서 "2. 논의 내용, 3. 논의 내용, 4. 논의 내용"처럼 같은 소제목이 되풀이되는 것을 막는다(6차 비개발 store 회의록)
     */
    public static List<String> mergedHeadings(List<String> pages) {
        if (pages == null) return null;
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<String> out = new ArrayList<>();
        for (String page : pages) {
            if (page == null) {
                out.add(null);
                continue;
            }
            List<String> kept = new ArrayList<>();
            for (String l : lines(page)) {
                Matcher h = HEADING.matcher(l.strip());
                if (h.matches() && h.group(1).length() == 2 && !seen.add(h.group(2).replace("**", "").replaceFirst("^\\d+[.)]\\s*", "").strip())) continue;
                kept.add(l);
            }
            out.add(String.join("\n", kept));
        }
        return out;
    }

    /** 기호를 걷어 낸 일반 글 */
    public static String plain(String page) {
        return plain(page, false);
    }

    /** plain 과 같되 표 행을 "| 칸 | 칸 |" 로 둔다(구분선은 뺌). 나열 검사가 표의 내용 칸 끝말을 보려면 칸이 나뉘어 있어야 한다 */
    public static String plainKeepTables(String page) {
        return plain(page, true);
    }

    private static String plain(String page, boolean keepTables) {
        if (page == null) return "";
        List<String> out = new ArrayList<>();
        List<String> all = lines(page);
        // 머리 정보(문서번호·작성일 같은 번호·날짜 줄)는 검사용 글에서 뺀다. 소제목·목록 앞 번호("1. ", "붙임 1.")도 뺀다
        for (String l : all.subList(metaLineCount(all), all.size())) {
            String t = l.strip();
            if (t.startsWith("|") && SEPARATOR.matcher(t).matches() && t.contains("-")) continue;
            if (t.startsWith("|")) {
                out.add(keepTables ? "| " + String.join(" | ", cells(t)).replace("**", "").strip() + " |" : String.join(" ", cells(t)).replace("**", "").strip());
                continue;
            }
            Matcher h = HEADING.matcher(t);
            if (h.matches()) { out.add(h.group(2).replace("**", "")); continue; }
            Matcher b = BULLET.matcher(t);
            if (b.matches()) { out.add(b.group(1).replace("**", "")); continue; }
            out.add(l.replace("**", ""));
        }
        out.replaceAll(x -> x.replaceFirst("^\\s*(붙임\\s*)?\\d+[.)]\\s+", ""));
        return String.join("\n", out);
    }

    /**
     * 쪽별 글 저장용(RAG 가 그대로 임베딩): 표는 파이프 행 그대로(머리 행 포함, 구분선은 뺌), 소제목은 그냥 줄,
     * 머리 정보는 "키: 값" 줄, ** 같은 꾸밈 기호는 뺀다.
     */
    public static String ragText(String page) {
        if (page == null) return "";
        List<String> out = new ArrayList<>();
        for (String l : lines(page)) {
            String t = l.strip();
            if (t.startsWith("|")) {
                if (SEPARATOR.matcher(t).matches() && t.contains("-")) continue;
                out.add("| " + String.join(" | ", cells(t)).replace("**", "") + " |");
                continue;
            }
            Matcher h = HEADING.matcher(t);
            if (h.matches()) { out.add(h.group(2).replace("**", "")); continue; }
            out.add(l.replace("**", "").stripTrailing());
        }
        return String.join("\n", out).strip();
    }

    /** 첫 쪽 맨 앞 머리 정보 블록을 meta 로 바꾼다(first 에 든 키를 맨 앞에). 머리 정보가 없던 글이면 블록과 빈 줄을 새로 붙인다 */
    public static List<String> withMeta(List<String> pages, Map<String, String> meta, List<String> first) {
        List<String> ls = lines(pages.getFirst());
        List<String> rest = new ArrayList<>(ls.subList(metaLineCount(ls), ls.size()));
        StringBuilder head = new StringBuilder();
        for (String k : first) if (meta.containsKey(k)) head.append(k).append(": ").append(meta.get(k).replace('\n', ' ')).append('\n');
        for (var e : meta.entrySet()) if (!first.contains(e.getKey())) head.append(e.getKey()).append(": ").append(e.getValue().replace('\n', ' ')).append('\n');
        while (!rest.isEmpty() && rest.getFirst().isBlank()) rest.removeFirst();
        List<String> out = new ArrayList<>(pages);
        out.set(0, head + "\n" + String.join("\n", rest));
        return out;
    }

    private static List<String> lines(String s) {
        return new ArrayList<>(List.of(s.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)));
    }

    /** 글 맨 앞에서 이어지는 머리 정보 줄 수 */
    static int metaLines(String page) {
        return metaLineCount(lines(page == null ? "" : page));
    }

    private static int metaLineCount(List<String> ls) {
        int n = 0;
        while (n < ls.size() && !ls.get(n).isBlank() && keyOf(ls.get(n)) != null) n++;
        return n;
    }

    /**
     * i 줄부터 이어지는 "키: 값" 머리 정보 줄 수. 글 중간(답장 메일, 이어 붙은 문서)에 머리 블록이 나온 경우에만 센다:
     * 머리 줄이 2개 이상이거나 "문서 종류:" 줄이 있을 때(본문 한 줄 "장소: …" 는 일반 글). 아니면 0
     */
    private static int midMetaCount(List<String> ls, int i) {
        int n = 0;
        boolean kind = false;
        while (i + n < ls.size() && !ls.get(i + n).isBlank()) {
            String k = keyOf(ls.get(i + n));
            if (k == null) break;
            if (k.equals("문서 종류")) kind = true;
            n++;
        }
        return n >= 2 || kind ? n : 0;
    }

    private static Map<String, String> metaOf(List<String> ls) {
        Map<String, String> m = new LinkedHashMap<>();
        int n = metaLineCount(ls);
        for (int i = 0; i < n; i++) {
            String l = ls.get(i);
            m.put(keyOf(l), l.substring(colon(l) + 1).strip());
        }
        return m;
    }

    private static int colon(String l) {
        int a = l.indexOf(':'), b = l.indexOf('：');
        return a < 0 ? b : b < 0 ? a : Math.min(a, b);
    }

    private static String keyOf(String l) {
        int c = colon(l);
        if (c <= 0) return null;
        String k = l.substring(0, c).strip().replace("**", "");
        return META_KEYS.contains(k) ? k : null;
    }

    private static String toHtml(List<String> ls, int[] section) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < ls.size()) {
            String t = ls.get(i).strip();
            if (t.isEmpty()) { i++; continue; }
            int block = midMetaCount(ls, i);
            if (block > 0) {
                Map<String, String> m = metaOf(ls.subList(i, i + block));
                sb.append(PdfHtmlService.midMeta(m));
                i += block;
                continue;
            }
            Matcher h = HEADING.matcher(t);
            if (h.matches()) {
                String tag = h.group(1).length() == 1 ? "h1" : "h2";
                String text = h.group(2);
                if (tag.equals("h2")) text = ++section[0] + ". " + text.replaceFirst("^\\s*\\d+\\s*[.)]\\s*", "");
                sb.append('<').append(tag).append('>').append(inline(text)).append("</").append(tag).append(">\n");
                i++;
            } else if (BULLET.matcher(t).matches()) {
                sb.append("<ul>");
                while (i < ls.size()) {
                    Matcher b = BULLET.matcher(ls.get(i).strip());
                    if (!b.matches()) break;
                    sb.append("<li>").append(inline(b.group(1))).append("</li>");
                    i++;
                }
                sb.append("</ul>\n");
            } else if (t.startsWith("|")) {
                List<List<String>> rows = new ArrayList<>();
                boolean header = false;
                while (i < ls.size() && ls.get(i).strip().startsWith("|")) {
                    String r = ls.get(i).strip();
                    if (SEPARATOR.matcher(r).matches() && r.contains("-")) { if (rows.size() == 1) header = true; }
                    else rows.add(cells(r));
                    i++;
                }
                sb.append(table(rows, header));
            } else {
                String cls = SUB_ITEM.matcher(t).find() ? " class=\"sub\"" : t.startsWith("붙임") ? " class=\"att\"" : "";
                sb.append("<p").append(cls).append('>').append(inline(t)).append("</p>\n");
                i++;
            }
        }
        return sb.toString();
    }

    static List<String> cells(String row) {
        String r = row.strip();
        if (r.startsWith("|")) r = r.substring(1);
        if (r.endsWith("|")) r = r.substring(0, r.length() - 1);
        List<String> out = new ArrayList<>();
        for (String c : r.split("\\|", -1)) out.add(c.strip());
        return out;
    }

    private static String table(List<List<String>> rows, boolean header) {
        if (rows.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("<table>");
        for (int r = 0; r < rows.size(); r++) {
            boolean th = header && r == 0;
            if (th) sb.append("<thead>");
            sb.append("<tr>");
            for (String c : rows.get(r)) {
                String tag = th ? "th" : "td";
                sb.append('<').append(tag);
                sb.append('>').append(inline(c)).append("</").append(tag).append('>');
            }
            sb.append(th ? "</tr></thead>" : "</tr>");
        }
        return sb.append("</table>\n").toString();
    }

    /** HTML 로 이스케이프한 뒤 **굵게** 만 바꾼다 */
    static String inline(String s) {
        return BOLD.matcher(escapeHtml(s)).replaceAll("<strong>$1</strong>");
    }

    static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
