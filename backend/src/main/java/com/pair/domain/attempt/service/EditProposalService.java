package com.pair.domain.attempt.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI 답변 속 파일 수정 제안. 형식:
 * <pre>
 * ```edit path=src/shop/OrderService.java
 * <<<<<<< SEARCH
 * (바꿀 원래 내용)
 * =======
 * (새 내용)
 * >>>>>>> REPLACE
 * ```
 * </pre>
 * 블록 하나가 제안 하나이고, 안에 SEARCH/REPLACE 쌍이 여러 개 있을 수 있다. 응시자가 [적용]을 누르면 모두 한 번에 반영한다.
 * SEARCH 가 비어 있으면 새 파일 만들기다.
 */
public final class EditProposalService {

    private EditProposalService() {
    }

    public record Hunk(String search, String replace) {}

    public record Proposal(int index, String path, List<Hunk> hunks) {
        public boolean newFile() {
            return hunks.size() == 1 && hunks.getFirst().search().isBlank();
        }
    }

    /**
     * 프런트(src/lib/edits.ts)와 같은 규칙이어야 한다.
     * 블록은 시작 줄(```edit path=)부터 다음 시작 줄 전까지이고, 그 안의 SEARCH/REPLACE 쌍을 모두 읽는다.
     * 그래서 새 내용에 ``` 코드블록이 들어 있어도, 끝 펜스가 없어도 읽힌다. 쌍이 하나도 없으면 첫 ``` 줄까지를 깨진 블록으로 센다.
     */
    // 경로에 공백이 있어도 된다("의사결정 메모.md"). 줄 끝까지가 경로다.
    static final Pattern START = Pattern.compile("```edit[ \\t]+path=([^\\r\\n]+?)[ \\t]*\\r?\\n");
    static final Pattern HUNK = Pattern.compile(
            "<<<<<<< SEARCH\\r?\\n(.*?)(?:\\r?\\n)?=======\\r?\\n(.*?)(?:\\r?\\n)?>>>>>>> REPLACE", Pattern.DOTALL);
    private static final Pattern FENCE = Pattern.compile("\\r?\\n```");

    public static List<Proposal> parse(String text) {
        List<Proposal> out = new ArrayList<>();
        if (text == null) return out;
        List<int[]> starts = new ArrayList<>();
        Matcher m = START.matcher(text);
        while (m.find()) starts.add(new int[] {m.start(), m.end()});
        int i = 0;
        for (int k = 0; k < starts.size(); k++) {
            int bodyFrom = starts.get(k)[1];
            String body = text.substring(bodyFrom, k + 1 < starts.size() ? starts.get(k + 1)[0] : text.length());
            List<Hunk> hunks = new ArrayList<>();
            Matcher h = HUNK.matcher(body);
            while (h.find()) hunks.add(new Hunk(h.group(1), h.group(2)));
            if (hunks.isEmpty() && !FENCE.matcher(body).find()) continue; // 끝까지 안 닫힌 깨진 블록은 제안으로 세지 않는다
            if (!hunks.isEmpty()) out.add(new Proposal(i, pathOf(text, starts.get(k)), hunks));
            i++; // 형식이 깨진 블록도 번호는 센다 (프런트 순서와 맞추기 위해)
        }
        return out;
    }

    private static String pathOf(String text, int[] start) {
        Matcher m = START.matcher(text.substring(start[0], start[1]));
        m.matches();
        return m.group(1).trim();
    }

    /**
     * 현재 파일 내용에 제안을 적용한 결과. 바꿀 부분을 찾지 못하면 빈 값.
     * @param current 지금 파일 내용, 파일이 없으면 null
     */
    public static Optional<String> apply(Proposal p, String current) {
        if (p.newFile()) {
            return current == null || current.isBlank() ? Optional.of(p.hunks().getFirst().replace()) : Optional.empty();
        }
        if (current == null) return Optional.empty();
        boolean crlf = current.contains("\r\n");
        String s = current.replace("\r\n", "\n");
        for (Hunk h : p.hunks()) {
            String search = h.search().replace("\r\n", "\n");
            String replace = h.replace().replace("\r\n", "\n");
            int at = s.indexOf(search);
            if (at < 0 || search.isEmpty()) {
                Optional<int[]> loose = looseFind(s, search);
                if (loose.isEmpty()) return Optional.empty();
                int[] r = loose.get();
                s = s.substring(0, r[0]) + replace + s.substring(r[1]);
            } else {
                s = s.substring(0, at) + replace + s.substring(at + search.length());
            }
        }
        return Optional.of(crlf ? s.replace("\n", "\r\n") : s);
    }

    /** 줄마다 오른쪽 공백을 무시하고 연속된 줄을 찾는다. 찾으면 원문 기준 [시작, 끝) 위치. */
    static Optional<int[]> looseFind(String s, String search) {
        String[] want = search.split("\n", -1);
        if (want.length == 0 || search.isBlank()) return Optional.empty();
        String[] lines = s.split("\n", -1);
        int[] starts = new int[lines.length + 1];
        for (int i = 0, pos = 0; i < lines.length; i++) {
            starts[i] = pos;
            pos += lines[i].length() + 1;
        }
        starts[lines.length] = s.length() + 1;
        outer:
        for (int i = 0; i + want.length <= lines.length; i++) {
            for (int j = 0; j < want.length; j++) {
                if (!lines[i + j].stripTrailing().equals(want[j].stripTrailing())) continue outer;
            }
            int end = starts[i + want.length] - 1;
            return Optional.of(new int[] {starts[i], Math.min(end, s.length())});
        }
        return Optional.empty();
    }
}
