package com.pair.domain.taskgen.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;

/**
 * BIZ 문서 종류(회의록·보고서·정산·대조서·공문)와 종류별 목차 틀.
 * 틀은 resources/taskgen/doc-kinds.md 한 파일에 있다. 문서 목록(설계도 docs)마다 종류를 정하고(한 과제 안에서 같은 종류가 겹치지 않게),
 * 작성 프롬프트에 그 종류의 틀을 넣고, 작성한 문서가 머리 정보와 종류의 소제목을 갖췄는지 검사한다.
 */
public final class DocKindService {

    private DocKindService() {}

    public static final String CHECK = "문서 머리 정보와 종류별 소제목";

    /** 종류 하나의 틀: 소제목 키워드, 최소 개수, 프롬프트에 넣을 글 */
    public record Kind(String name, List<String> headings, int min, String guide) {}

    private static volatile Map<String, Kind> kinds;

    /** 파일에 적힌 순서(회의록, 보고서, 정산·대조서, 공문) */
    public static Map<String, Kind> kinds() {
        Map<String, Kind> k = kinds;
        if (k == null) kinds = k = load();
        return k;
    }

    private static Map<String, Kind> load() {
        String text;
        try (InputStream in = DocKindService.class.getResourceAsStream("/taskgen/doc-kinds.md")) {
            if (in == null) throw new IllegalStateException("문서 종류 틀 파일을 찾지 못했습니다: taskgen/doc-kinds.md");
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, Kind> out = new LinkedHashMap<>();
        for (String block : text.replace("\r\n", "\n").split("(?m)^# ")) {
            if (block.isBlank()) continue;
            String[] lines = block.split("\n");
            String name = lines[0].strip();
            List<String> headings = List.of();
            int min = 3;
            StringBuilder guide = new StringBuilder();
            boolean inGuide = false;
            for (int i = 1; i < lines.length; i++) {
                String l = lines[i];
                if (inGuide) { guide.append(l).append('\n'); continue; }
                if (l.startsWith("소제목:")) headings = List.of(l.substring(4).strip().split("\\s*\\|\\s*"));
                else if (l.startsWith("최소:")) min = Integer.parseInt(l.substring(3).strip());
                else if (l.startsWith("머리 정보:")) guide.append("머리 정보 키(\"키: 값\" 줄, 맨 앞): ").append(l.substring(6).strip()).append('\n');
                else if (l.startsWith("틀:")) inGuide = true;
            }
            out.put(name, new Kind(name, headings, min, guide.toString().strip()));
        }
        return out;
    }

    /** 문서 계획의 문서마다 종류를 정한다. 경로·역할 말이 맞는 종류를 먼저 주고, 겹치면 아직 안 쓴 종류로 바꾼다(문서가 종류 수보다 많으면 한 바퀴 돈 뒤 겹침을 허용) */
    public static Map<String, String> assign(List<BlueprintDto.Doc> docs) {
        List<String> names = new ArrayList<>(kinds().keySet());
        Map<String, String> out = new LinkedHashMap<>();
        Set<String> used = new LinkedHashSet<>();
        for (var d : docs == null ? List.<BlueprintDto.Doc>of() : docs) {
            String want = guess(d.path() + " " + (d.role() == null ? "" : d.role()));
            if (want == null || used.contains(want)) {
                want = null;
                for (String n : names) if (!used.contains(n)) { want = n; break; }
                if (want == null) { used.clear(); want = names.get(out.size() % names.size()); }
            }
            used.add(want);
            out.put(d.path(), want);
        }
        return out;
    }

    private static String guess(String s) {
        if (s.contains("회의") || s.contains("미팅")) return "회의록";
        if (s.contains("정산") || s.contains("대조") || s.contains("대장") || s.contains("내역") || s.contains("명세")) return "정산·대조서";
        if (s.contains("공문") || s.contains("안내") || s.contains("통보") || s.contains("공고") || s.contains("공지")) return "공문";
        if (s.contains("보고") || s.contains("검토") || s.contains("결과")) return "보고서";
        return null;
    }

    /** 작성 입력에 붙이는 종류와 틀 */
    public static String promptFor(String kind) {
        Kind k = kinds().get(kind);
        if (k == null) return "";
        return "문서 종류: " + kind + "\n이 종류의 구성(머리 정보 문서 종류에는 \"" + kind + "\"를 쓴다):\n" + k.guide() + "\n";
    }

    /**
     * 머리 정보 블록과 소제목을 본다. 머리 정보의 종류·문서번호는 withHead 가 코드로 채우므로 거의 실패하지 않는다.
     * 소제목이 틀과 거의 안 맞으면(1개 이하) 실패(작성 다시), 조금 모자라면 경고만 한다(재생성 비용을 아끼려고)
     */
    public static GenCheckResultDto check(BlueprintDto bp, List<BizDraftDto.DocDraft> docs) {
        Map<String, String> assigned = assign(bp.docs());
        List<String> bad = new ArrayList<>();
        List<String> warn = new ArrayList<>();
        for (var d : docs == null ? List.<BizDraftDto.DocDraft>of() : docs) {
            String kindName = assigned.get(d.path());
            Kind kind = kindName == null ? null : kinds().get(kindName);
            if (kind == null || d.pages() == null || d.pages().isEmpty()) continue;
            String problem = problem(kind, d.pages());
            if (problem == null) continue;
            String msg = BizCheckService.titleOf(d.path()) + "(" + kind.name() + "): " + problem;
            if (!PdfMarkdownService.isMarkdown(d.pages()) || hits(kind, d.pages()) <= 1) bad.add(msg);
            else warn.add(msg);
        }
        if (!bad.isEmpty()) return new GenCheckResultDto(CHECK, false, String.join(" / ", bad));
        if (!warn.isEmpty()) return new GenCheckResultDto(CHECK, false, String.join(" / ", warn), GenCheckResultDto.WARN);
        return new GenCheckResultDto(CHECK, true, "문서마다 머리 정보와 종류별 소제목이 있습니다.");
    }

    /** 문서 종류·문서번호 줄이 없으면 첫 쪽 맨 앞에 코드가 채운다(AI 가 빠뜨려도 다시 쓰지 않게) */
    public static List<String> withHead(String kind, String path, List<String> pages) {
        if (kind == null || pages == null || pages.isEmpty()) return pages;
        var meta = PdfMarkdownService.parse(pages).meta();
        StringBuilder add = new StringBuilder();
        if (!meta.containsKey("문서 종류")) add.append("문서 종류: ").append(kind).append((char) 10);
        if (!meta.containsKey("문서번호")) add.append("문서번호: ").append(code(kind)).append('-').append(String.format("%03d", Math.floorMod(path.hashCode(), 900) + 100)).append((char) 10);
        if (add.isEmpty()) return pages;
        List<String> out = new ArrayList<>(pages);
        out.set(0, add + (meta.isEmpty() ? String.valueOf((char) 10) : "") + pages.getFirst());
        return out;
    }

    private static String code(String kind) {
        return switch (kind) {
            case "회의록" -> "MIN";
            case "보고서" -> "RPT";
            case "공문" -> "OFC";
            default -> "STL";
        };
    }

    static int hits(Kind kind, List<String> pages) {
        List<String> headings = new ArrayList<>();
        for (String p : pages) headings.addAll(PdfMarkdownService.headings(p));
        int hit = 0;
        for (String want : kind.headings()) {
            boolean found = false;
            for (String part : want.split("·")) {
                for (String h : headings) if (h.replaceAll("^[\\d.\\s]+", "").contains(part.strip())) { found = true; break; }
            }
            if (found) hit++;
        }
        return hit;
    }

    static String problem(Kind kind, List<String> pages) {
        if (!PdfMarkdownService.isMarkdown(pages)) return "머리 정보 블록과 소제목이 없습니다";
        var parsed = PdfMarkdownService.parse(pages);
        List<String> missingMeta = new ArrayList<>();
        for (String key : List.of("문서 종류", "문서번호", "작성일", "작성 부서")) if (!parsed.meta().containsKey(key)) missingMeta.add(key);
        if (!missingMeta.isEmpty()) return "첫 쪽 맨 앞 머리 정보에 " + missingMeta + " 줄이 없습니다";
        List<String> headings = new ArrayList<>();
        for (String p : pages) headings.addAll(PdfMarkdownService.headings(p));
        int hit = 0;
        List<String> missing = new ArrayList<>();
        for (String want : kind.headings()) {
            boolean found = false;
            for (String part : want.split("·")) {
                for (String h : headings) if (h.replaceAll("^[\\d.\\s]+", "").contains(part.strip())) { found = true; break; }
            }
            if (found) hit++;
            else missing.add(want);
        }
        return hit >= Math.min(kind.min(), kind.headings().size()) ? null
                : "소제목이 모자랍니다(" + kind.headings() + " 중 " + kind.min() + "개 이상, 없는 것: " + missing + ")";
    }
}
