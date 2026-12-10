package com.pair.domain.taskgen.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 다시 쓰기 결과를 받아들이기 전의 값싼 안전망. 모델이 입력 틀의 라벨을 글에 남기거나, 머리 정보 줄을 지우거나, 소제목을 잃으면 거절한다.
 * 머리 정보는 모델에게 아예 주지 않고(떼어 내기) 다시 쓴 뒤 코드가 그대로 붙인다
 */
public final class TaskFixGuardService {

    /** 입력 틀 라벨. 글 깨짐 검사(TextIntegrityService)도 같은 목록을 쓴다 */
    static final Pattern LABEL = Pattern.compile("\\[(?:문제|지금 글)[^\\]]*\\]|\\(수정본\\)|고친 글입니다|PROBLEMS:|CURRENT TEXT:");

    private TaskFixGuardService() {}

    /** head: 첫 쪽 맨 앞 머리 정보 줄들(없으면 빈 글), body: 머리 정보를 뗀 쪽들 */
    public record Split(String head, List<String> body) {}

    /** 첫 쪽 맨 앞의 머리 정보 줄을 뗀다. 머리 정보가 없으면 head 는 빈 글이고 pages 는 그대로다 */
    public static Split split(List<String> pages) {
        if (pages.isEmpty()) return new Split("", pages);
        String first = pages.getFirst();
        int n = PdfMarkdownService.metaLines(first);
        if (n == 0) return new Split("", pages);
        List<String> lines = List.of(first.replace("\r\n", "\n").split("\n", -1));
        String head = String.join("\n", lines.subList(0, n));
        String rest = String.join("\n", lines.subList(n, lines.size())).strip();
        List<String> body = new ArrayList<>(pages);
        body.set(0, rest);
        return new Split(head, body);
    }

    /** 뗀 머리 정보를 첫 쪽 앞에 다시 붙인다 */
    public static List<String> attach(String head, List<String> pages) {
        if (head.isEmpty() || pages.isEmpty()) return pages;
        List<String> out = new ArrayList<>(pages);
        out.set(0, head + "\n\n" + pages.getFirst());
        return out;
    }

    /** 받아들일 수 없는 이유(없으면 null). before 와 after 는 머리 정보를 붙인 쪽들이다 */
    public static String problem(List<String> before, List<String> after) {
        String joined = String.join("\n", after);
        var label = LABEL.matcher(joined);
        if (label.find()) return "다시 쓴 글에 입력 틀의 라벨이 남아 거절: " + label.group();
        Split was = split(before);
        Split now = split(after);
        if (!was.head().equals(now.head())) return "다시 쓴 글에서 머리 정보 줄이 바뀌어 거절";
        Set<String> kept = new HashSet<>();
        for (String p : after) kept.addAll(PdfMarkdownService.headings(p));
        for (String p : before) {
            for (String h : PdfMarkdownService.headings(p)) if (!kept.contains(h)) return "다시 쓴 글에서 소제목이 없어져 거절: " + h;
        }
        return null;
    }
}
