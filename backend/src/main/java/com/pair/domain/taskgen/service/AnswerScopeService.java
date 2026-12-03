package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 정답이 바꾸는 범위(좋은_과제_기준.md Q2, 6장): 정답은 결함 고침과 새 기능(추가 메서드) 말고는 시작 코드를 바꾸지 않아야 한다.
 * 문구를 줄이거나 서식을 바꾸거나 무관한 메서드를 정리하면 변경 줄이 부풀어 "맡길 거리"로 잘못 읽힌다.
 * 이 클래스는 변경을 줄이 아니라 문장(statement) 단위로 세고, 바뀐 기존 메서드가 결함 메서드와 새 기능 메서드뿐인지 본다. 모델을 부르지 않는다
 */
final class AnswerScopeService {

    static final String CHECK = "정답이 결함과 새 기능만 바꿈";
    /** 허용된 메서드 밖에서 바뀐 문장의 합이 이 값을 넘으면 실패 */
    static final int MAX_UNRELATED_STATEMENTS = 6;

    private static final Pattern HEADER = Pattern.compile("(\\w+)\\s*\\(([^()]*)\\)\\s*(?:throws\\s+[\\w.,\\s]+)?\\{");
    private static final Set<String> KEYWORDS = Set.of("if", "for", "while", "switch", "catch", "try", "synchronized", "return", "else", "do");
    private static final Pattern WHERE_METHOD = Pattern.compile("([A-Z]\\w*)\\.([a-z]\\w*)");
    private static final Pattern WHERE_CLASS = Pattern.compile("(?<![\\w.])([A-Z]\\w*)(?![\\w(])");

    private AnswerScopeService() {}

    // ---- 문장 단위로 센 변경 ----

    /** 두 코드에서 바뀐 문장 수(추가+삭제). 줄바꿈·공백·들여쓰기는 무시하고, 여러 줄에 걸친 한 문장은 하나로 센다 */
    static int changedStatements(String before, String after) {
        Map<String, Integer> diff = new HashMap<>();
        for (String s : statements(before)) diff.merge(s, -1, Integer::sum);
        for (String s : statements(after)) diff.merge(s, 1, Integer::sum);
        int n = 0;
        for (int v : diff.values()) n += Math.abs(v);
        return n;
    }

    /** 코드를 ; { } 에서 끊은 문장들(공백을 모두 지운 꼴, 빈 것 제외). 문자열 안의 구분 기호는 무시한다 */
    static List<String> statements(String code) {
        List<String> out = new ArrayList<>();
        if (code == null) return out;
        String masked = mask(code);
        int from = 0;
        for (int i = 0; i < masked.length(); i++) {
            char c = masked.charAt(i);
            if (c == ';' || c == '{' || c == '}') {
                add(out, code.substring(from, i));
                from = i + 1;
            }
        }
        add(out, code.substring(from));
        return out;
    }

    private static void add(List<String> out, String raw) {
        String s = raw.replaceAll("\\s+", "");
        if (!s.isEmpty()) out.add(s);
    }

    /** 문자열·문자 리터럴과 주석의 속을 공백으로 바꾼 같은 길이의 글(괄호 짝과 구분 기호를 셀 때 쓴다) */
    static String mask(String code) {
        char[] c = code.toCharArray();
        int n = c.length;
        int i = 0;
        while (i < n) {
            if (c[i] == '/' && i + 1 < n && c[i + 1] == '/') {
                while (i < n && c[i] != '\n') c[i++] = ' ';
            } else if (c[i] == '/' && i + 1 < n && c[i + 1] == '*') {
                int end = code.indexOf("*/", i + 2);
                int stop = end < 0 ? n : end + 2;
                while (i < stop) { if (c[i] != '\n') c[i] = ' '; i++; }
            } else if (c[i] == '"' && code.startsWith("\"\"\"", i)) {
                int end = code.indexOf("\"\"\"", i + 3);
                int stop = end < 0 ? n : end + 3;
                for (int k = i; k < stop; k++) if (c[k] != '\n') c[k] = ' ';
                i = stop;
            } else if (c[i] == '"' || c[i] == '\'') {
                char q = c[i];
                int k = i + 1;
                while (k < n && c[k] != q && c[k] != '\n') k += c[k] == '\\' ? 2 : 1;
                int stop = Math.min(k + 1, n);
                for (int j = i + 1; j < stop - 1; j++) c[j] = ' ';
                i = stop;
            } else {
                i++;
            }
        }
        return new String(c);
    }

    // ---- 메서드 단위 ----

    /** 파일의 메서드(생성자 포함) 이름/인자 수 → 본문(공백 제거). 같은 키가 또 나오면 #2, #3 을 붙인다 */
    static Map<String, String> methods(String code) {
        Map<String, String> out = new LinkedHashMap<>();
        if (code == null) return out;
        String masked = mask(code);
        Matcher m = HEADER.matcher(masked);
        int searchFrom = 0;
        while (m.find(searchFrom)) {
            searchFrom = m.end();
            String name = m.group(1);
            if (KEYWORDS.contains(name) || !isMember(masked, m.start(), m.start(1))) continue;
            int open = m.end() - 1;
            int close = matching(masked, open);
            if (close < 0) break;
            String params = m.group(2).strip();
            int arity = params.isEmpty() ? 0 : (int) params.chars().filter(ch -> ch == ',').count() + 1;
            String key = name + "/" + arity;
            for (int k = 2; out.containsKey(key); k++) key = name + "/" + arity + "#" + k;
            out.put(key, code.substring(open + 1, close));
            searchFrom = close + 1; // 본문 속은 건너뛴다(중첩 클래스의 메서드는 바깥 메서드의 변경으로 센다)
        }
        return out;
    }

    /** 클래스 멤버 자리인가: 앞 낱말이 new·return·점이 아니고 괄호 안이 아니다 */
    private static boolean isMember(String masked, int headerStart, int nameStart) {
        int i = nameStart - 1;
        while (i >= 0 && Character.isWhitespace(masked.charAt(i))) i--;
        if (i < 0) return true;
        char c = masked.charAt(i);
        if (c == '.' || c == '(' || c == ',' || c == '=' || c == '!' || c == '&' || c == '|' || c == '-' || c == '+') return false;
        int end = i + 1;
        while (i >= 0 && (Character.isLetterOrDigit(masked.charAt(i)) || masked.charAt(i) == '_')) i--;
        String prev = masked.substring(i + 1, end);
        return !prev.equals("new") && !prev.equals("return") && !prev.equals("else") && !prev.equals("throw");
    }

    private static int matching(String masked, int open) {
        int depth = 0;
        for (int i = open; i < masked.length(); i++) {
            char c = masked.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }

    // ---- 검사 ----

    /** 파일 경로의 클래스 이름(확장자와 경로를 뗀 이름) */
    private static String classOf(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    /** 허용하는 (클래스.메서드) 와 메서드 이름을 안 적고 클래스만 적은 결함의 클래스 */
    private record Allowed(Set<String> methods, Set<String> wholeClasses) {
        boolean covers(String cls, String methodKey) {
            if (wholeClasses.contains(cls)) return true;
            String name = methodKey.substring(0, methodKey.indexOf('/'));
            return methods.contains(cls + "." + name);
        }
    }

    private static Allowed allowed(BlueprintDto bp) {
        Set<String> methods = new HashSet<>();
        Set<String> whole = new HashSet<>();
        for (var f : nz(bp.flaws())) {
            String where = f.where() == null ? "" : f.where().replaceAll("\\([^)]*\\)", " ");
            Set<String> withMethod = new HashSet<>();
            Matcher m = WHERE_METHOD.matcher(where);
            while (m.find()) {
                methods.add(m.group(1) + "." + m.group(2));
                withMethod.add(m.group(1));
            }
            Matcher c = WHERE_CLASS.matcher(where);
            while (c.find()) if (!withMethod.contains(c.group(1))) whole.add(c.group(1));
        }
        for (String a : nz(bp.api())) {
            var s = OutputCaseService.signature(a);
            if (s != null && s.added()) methods.add(s.cls() + "." + s.method());
        }
        return new Allowed(methods, whole);
    }

    /**
     * 정답이 바꾼 기존 메서드 중 결함 메서드(flaws.where)와 새 기능(추가) 메서드 밖의 것이 있으면, 그 바뀐 문장의 합이 MAX_UNRELATED_STATEMENTS 를 넘을 때 건다.
     * 새로 만든 메서드(도우미)는 보지 않는다. 걸리면 정답 단계를 다시 한다
     */
    static GenCheckResultDto check(BlueprintDto bp, List<FileDraft> start, List<FileDraft> solution) {
        Allowed ok = allowed(bp);
        Map<String, String> startByPath = new HashMap<>();
        for (FileDraft f : nz(start)) if (f != null && f.path() != null && f.content() != null) startByPath.put(f.path(), f.content());
        int total = 0;
        Set<String> where = new LinkedHashSet<>();
        for (FileDraft f : nz(solution)) {
            if (f == null || f.path() == null || f.content() == null || !startByPath.containsKey(f.path())) continue;
            String cls = classOf(f.path());
            Map<String, String> before = methods(startByPath.get(f.path()));
            Map<String, String> after = methods(f.content());
            for (var e : before.entrySet()) {
                if (ok.covers(cls, e.getKey())) continue;
                String now = after.get(e.getKey());
                int changed = now == null ? statements(e.getValue()).size() : changedStatements(e.getValue(), now);
                if (changed > 0) {
                    total += changed;
                    where.add(cls + "." + e.getKey().substring(0, e.getKey().indexOf('/')) + " " + changed + "문장");
                }
            }
        }
        if (total <= MAX_UNRELATED_STATEMENTS) return new GenCheckResultDto(CHECK, true, "정답이 결함 메서드와 새 기능 밖의 기존 메서드를 거의 바꾸지 않습니다(" + total + "문장).");
        return new GenCheckResultDto(CHECK, false, "정답이 결함 메서드(flaws.where)와 추가 기능 밖의 기존 메서드를 고쳤습니다(" + total + "문장): " + String.join(", ", where)
                + ". 정답은 결함을 고치는 메서드와 추가 메서드(와 그에 필요한 새 도우미)만 바꾸고, 문구 줄이기·서식·정리·이름 바꾸기로 다른 메서드를 건드리지 마세요(바꾸지 않은 메서드는 시작 코드와 글자까지 같게)");
    }
}
