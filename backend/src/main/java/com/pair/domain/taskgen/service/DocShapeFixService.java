package com.pair.domain.taskgen.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 문서 모양 검사(BizCheckService.sizeProblem, layoutProblem)에 걸리기 전에 코드가 내용을 바꾸지 않고 고친다. 모델을 부르지 않는다.
 * 목록 항목이 종류 상한을 넘으면 끝 항목을 바로 앞 항목에 합치고, 300자를 넘는 문단은 문장 경계에서 나눈다(문장은 그대로라 사실 원문 검사에 영향이 없다).
 * 고쳐도 남는 문제(한 문장이 300자를 넘음 등)는 검사가 그대로 알려 그 단계만 다시 만든다
 */
final class DocShapeFixService {

    private DocShapeFixService() {}

    private static final Pattern ITEM_MARK = Pattern.compile("^(\\s*)(-\\s+|\\d+\\.\\s+|[가-하]\\.\\s+)");

    /** kind 가 null 이거나 상한을 모르면 항목 합치기는 하지 않는다. 바뀐 것이 없으면 같은 목록을 돌려준다 */
    static List<String> fixed(String kind, List<String> pages) {
        return fixed(kind, pages, List.of());
    }

    /** facts: 이 문서 자리의 설계도 사실 문장. 사실이 든 표 행은 표 줄을 줄일 때 지킨다 */
    static List<String> fixed(String kind, List<String> pages, List<String> facts) {
        if (pages == null || pages.isEmpty()) return pages;
        List<String> out = new ArrayList<>(pages);
        DocKindService.Limit limit = DocKindService.limitOf(kind);
        if (limit != null) out = mergedItems(out, limit.items());
        out = trimmedRows(out, facts);
        out = out.stream().map(DocShapeFixService::splitLong).toList();
        out = tidyBlanks(out);
        // 14차: 필러 회의록 안건에 글 없는 "-" 줄이 남았다(필요한 문서만 지우던 것을 모든 문서로)
        out = TaskWritingService.withoutEmptyListLines(out);
        return out.equals(pages) ? pages : out;
    }

    private static final Pattern TABLE_SEP = Pattern.compile("^\\|[\\s:|-]+\\|?$");

    private static boolean isTableLine(String line) {
        return line.strip().startsWith("|");
    }

    private static boolean isHeading(String line) {
        return line.strip().startsWith("#");
    }

    /**
     * 13차: 본문이 빈 소제목(바로 다음이 다른 소제목이거나 문서 끝), 첫 칸이 빈 표 행("|  | 관리실 …|"), 이어지는 표에 되풀이된 머리줄(머리글+구분줄)을 지운다.
     * 내용을 지어내지 않고 빈 껍데기만 걷는다. 첫 쪽 머리 정보 블록(첫 빈 줄까지)은 건드리지 않는다. 바뀐 것이 없으면 같은 목록
     */
    static List<String> tidyBlanks(List<String> pages) {
        if (pages == null || pages.isEmpty()) return pages;
        // 한 줄씩 펴서 쪽 번호와 함께 두고, 지울 줄 번호를 모은다
        List<String> lines = new ArrayList<>();
        List<Integer> pageOf = new ArrayList<>();
        for (int p = 0; p < pages.size(); p++) {
            for (String l : (pages.get(p) == null ? "" : pages.get(p)).split("\n", -1)) {
                lines.add(l);
                pageOf.add(p);
            }
        }
        java.util.Set<Integer> drop = new java.util.HashSet<>();
        int start = 0;
        while (start < lines.size() && !lines.get(start).isBlank()) start++; // 머리 정보 블록
        String lastHeader = null;
        boolean prevWasTableRow = false;
        for (int i = start; i < lines.size(); i++) {
            String t = lines.get(i).strip();
            if (t.isEmpty()) continue;
            if (isHeading(t)) {
                int j = i + 1;
                while (j < lines.size() && lines.get(j).isBlank()) j++;
                if (j >= lines.size() || isHeading(lines.get(j))) drop.add(i);
                prevWasTableRow = false;
                continue;
            }
            if (!isTableLine(t)) {
                prevWasTableRow = false;
                lastHeader = null;
                continue;
            }
            int next = i + 1;
            while (next < lines.size() && lines.get(next).isBlank()) next++;
            boolean headerRow = next < lines.size() && TABLE_SEP.matcher(lines.get(next).strip()).matches();
            if (headerRow) {
                if (prevWasTableRow && t.equals(lastHeader)) { // 이어지는 표에 같은 머리줄이 또 나옴
                    drop.add(i);
                    drop.add(next);
                    i = next;
                    continue;
                }
                lastHeader = t;
                prevWasTableRow = true;
                i = next;
                continue;
            }
            if (TABLE_SEP.matcher(t).matches()) continue;
            String[] cells = t.replaceAll("^\\|", "").replaceAll("\\|$", "").split("\\|", -1);
            boolean firstEmpty = cells.length > 1 && cells[0].isBlank() && java.util.Arrays.stream(cells).anyMatch(c -> !c.isBlank());
            if (firstEmpty) {
                drop.add(i);
                continue;
            }
            prevWasTableRow = true;
        }
        if (drop.isEmpty()) return pages;
        List<StringBuilder> built = new ArrayList<>();
        for (int p = 0; p < pages.size(); p++) built.add(new StringBuilder());
        List<Boolean> started = new ArrayList<>(java.util.Collections.nCopies(pages.size(), false));
        for (int i = 0; i < lines.size(); i++) {
            if (drop.contains(i)) continue;
            int p = pageOf.get(i);
            if (started.get(p)) built.get(p).append('\n');
            built.get(p).append(lines.get(i));
            started.set(p, true);
        }
        List<String> out = new ArrayList<>();
        for (StringBuilder b : built) out.add(b.toString().replaceAll("\\n{3,}", "\n\n"));
        return out;
    }

    /**
     * 표 줄(머리줄 포함, 구분줄 제외)이 상한(DocKindService.MAX_TABLE_ROWS)을 넘으면 끝쪽 행부터 지운다(19차: 한두 줄 넘었다고 문서를 통째로 다시 썼다).
     * 사실 문장이 든 행, 표의 머리줄, 표마다 마지막 데이터 행 하나는 지키고, 그래도 상한을 못 맞추면 있는 만큼만 줄인다. 바뀐 것이 없으면 같은 목록
     */
    static List<String> trimmedRows(List<String> pages, List<String> facts) {
        if (pages == null || pages.isEmpty()) return pages;
        List<String> lines = new ArrayList<>();
        List<Integer> pageOf = new ArrayList<>();
        for (int p = 0; p < pages.size(); p++) {
            for (String l : (pages.get(p) == null ? "" : pages.get(p)).split("\n", -1)) {
                lines.add(l);
                pageOf.add(p);
            }
        }
        int rows = 0;
        for (String l : lines) if (isTableLine(l) && !l.contains("---")) rows++;
        int excess = rows - DocKindService.MAX_TABLE_ROWS;
        if (excess <= 0) return pages;
        // 표마다 머리줄과 데이터 행의 번호를 센다
        List<Integer> removable = new ArrayList<>();
        int i = 0;
        while (i < lines.size()) {
            if (!isTableLine(lines.get(i))) { i++; continue; }
            int end = i;
            while (end < lines.size() && isTableLine(lines.get(end))) end++;
            List<Integer> data = new ArrayList<>();
            boolean sawSep = false;
            for (int k = i; k < end; k++) {
                if (TABLE_SEP.matcher(lines.get(k).strip()).matches()) { sawSep = true; continue; }
                if (sawSep) data.add(k);
            }
            for (int d = 1; d < data.size(); d++) { // 첫 데이터 행은 남긴다
                int k = data.get(d);
                String plain = lines.get(k).replace("|", " ");
                boolean fact = facts != null && facts.stream().anyMatch(f -> f != null && !f.isBlank() && GenTextService.containsLike(plain, f));
                if (!fact) removable.add(k);
            }
            i = end;
        }
        java.util.Collections.reverse(removable); // 끝쪽 행부터
        java.util.Set<Integer> drop = new java.util.HashSet<>();
        for (int k : removable) {
            if (drop.size() >= excess) break;
            drop.add(k);
        }
        if (drop.isEmpty()) return pages;
        List<StringBuilder> built = new ArrayList<>();
        for (int p = 0; p < pages.size(); p++) built.add(new StringBuilder());
        List<Boolean> started = new ArrayList<>(java.util.Collections.nCopies(pages.size(), false));
        for (int k = 0; k < lines.size(); k++) {
            if (drop.contains(k)) continue;
            int p = pageOf.get(k);
            if (started.get(p)) built.get(p).append('\n');
            built.get(p).append(lines.get(k));
            started.set(p, true);
        }
        return built.stream().map(StringBuilder::toString).toList();
    }

    private static boolean isItem(String line) {
        return BizCheckService.ITEM_LINE.matcher(line.strip()).matches();
    }

    private static int itemCount(List<String> pages) {
        int n = 0;
        for (String page : pages) for (String raw : page.split("\\R")) if (isItem(raw)) n++;
        return n;
    }

    /** 항목이 상한을 넘으면 같은 쪽에서 바로 앞 항목이 있는 끝 항목부터 앞 항목 글에 이어 붙인다(번호는 그대로 이어진다) */
    private static List<String> mergedItems(List<String> pages, int max) {
        List<String> out = new ArrayList<>(pages);
        while (itemCount(out) > max) {
            boolean merged = false;
            for (int p = out.size() - 1; p >= 0 && !merged; p--) {
                List<String> lines = new ArrayList<>(List.of(out.get(p).split("\n", -1)));
                int last = -1;
                for (int i = lines.size() - 1; i >= 0; i--) if (isItem(lines.get(i))) { last = i; break; }
                if (last < 0) continue;
                int prev = -1;
                for (int i = last - 1; i >= 0; i--) {
                    if (lines.get(i).isBlank()) continue;
                    if (isItem(lines.get(i))) prev = i;
                    break; // 항목이 아닌 줄이 끼면 다른 목록이라 합치지 않는다
                }
                if (prev < 0) continue;
                String tail = ITEM_MARK.matcher(lines.get(last)).replaceFirst("").strip();
                lines.set(prev, lines.get(prev).stripTrailing() + " " + tail);
                lines.remove(last);
                out.set(p, String.join("\n", lines));
                merged = true;
            }
            if (!merged) break;
        }
        return out;
    }

    /** 300자를 넘는 줄을 문장 경계에서 나눈다. 한 문장이 300자를 넘거나 굵게 표시가 쪼개지면 그 줄은 그대로 둔다 */
    private static String splitLong(String page) {
        List<String> out = new ArrayList<>();
        for (String raw : page.split("\n", -1)) {
            String t = raw.strip().replaceFirst("^-\\s+", "").replace("**", "");
            if (t.isEmpty() || t.startsWith("#") || t.startsWith("|") || t.length() <= BizCheckService.MAX_PARAGRAPH) {
                out.add(raw);
                continue;
            }
            List<String> chunks = chunks(raw);
            if (chunks == null) {
                out.add(raw);
                continue;
            }
            boolean bullet = raw.strip().startsWith("- ");
            for (int i = 0; i < chunks.size(); i++) {
                if (i == 0) out.add(chunks.getFirst());
                else if (bullet) out.add("- " + chunks.get(i));
                else {
                    out.add("");
                    out.add(chunks.get(i));
                }
            }
        }
        return String.join("\n", out);
    }

    /** 첫 조각은 줄 앞 표시(- , 1. )를 그대로 두고, 문장을 이어 붙이다 300자를 넘기 전에 끊는다. 나눌 수 없으면 null */
    private static List<String> chunks(String raw) {
        String lead = raw.substring(0, raw.length() - raw.stripLeading().length());
        String body = raw.strip();
        String mark = "";
        var m = ITEM_MARK.matcher(body);
        if (m.find()) {
            mark = m.group(2);
            body = body.substring(m.end());
        }
        List<String> sentences = List.of(body.split("(?<=[.!?])\\s+"));
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String s : sentences) {
            if (s.replace("**", "").length() > BizCheckService.MAX_PARAGRAPH) return null;
            if (!cur.isEmpty() && (cur + " " + s).replace("**", "").length() > BizCheckService.MAX_PARAGRAPH) {
                out.add(cur.toString());
                cur.setLength(0);
            }
            if (!cur.isEmpty()) cur.append(' ');
            cur.append(s);
        }
        if (!cur.isEmpty()) out.add(cur.toString());
        if (out.size() < 2 || out.stream().anyMatch(c -> c.split("\\*\\*", -1).length % 2 == 0)) return null;
        out.set(0, lead + mark + out.getFirst());
        return out;
    }
}
