package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Python·C++ 언어판의 요구사항·설명에 남은 Java 이름을 그 언어판 코드의 이름으로 바꾼다(M8, 글은 번역하지 않고 코드로만).
 * Java 원본 요구사항의 "만들 기능: `Class.method(Type name, …): Ret`" 줄을 번역한 시작 코드의 선언에서 찾아
 * Python 은 `Class.method(name: type, …) -> ret`, C++ 은 `ret Class::method(type name, …)` 로 쓰고,
 * 바로 아래 매개변수 줄·예시 JSON 의 메서드·매개변수 이름과 설명의 메서드 이름도 같이 바꾼다. 선언을 못 찾은 기능은 그대로 둔다.
 */
final class VariantTextService {

    private VariantTextService() {}

    private static final Pattern FEATURE = Pattern.compile("^(만들\\s*기능\\s*[:：]\\s*)`([A-Za-z_]\\w*)\\.([A-Za-z_]\\w*)\\(([^)]*)\\)[^`]*`(.*)$", Pattern.DOTALL);
    private static final Pattern PARAM = Pattern.compile("^(\\s*[-•*·]\\s*`?)([A-Za-z_]\\w*)(`?\\s*[:：].*)$", Pattern.DOTALL);
    private static final Pattern EXAMPLE = Pattern.compile("^예시(\\s*(공통|준비))?\\s*[:：]");
    private static final Pattern PY_CLASS = Pattern.compile("(?m)^class\\s+(\\w+)");
    private static final Pattern PY_DEF = Pattern.compile("(?m)^\\s+def\\s+(\\w+)\\s*\\(([^)]*)\\)\\s*(?:->\\s*([^:\\n]+?))?\\s*:");
    private static final Pattern CPP_CLASS = Pattern.compile("\\b(?:class|struct)\\s+(\\w+)\\s*(?::[^{;]*)?\\{");
    private static final Pattern CPP_DECL = Pattern.compile("(?m)^[ \\t]*((?:[\\w:<>,*&\\[\\] ]+?)\\s*[*&]?)\\s*\\b(\\w+)\\s*\\(([^()]*)\\)\\s*(const)?\\s*(?:noexcept)?\\s*(?:override)?\\s*;");

    /** 언어판 코드에서 찾은 함수 선언 하나 */
    record Decl(String className, String name, List<String> params, List<String> paramNames, String returns) {}

    /** 바꾼 기능 하나: 언어판 선언과 Java 원본의 매개변수 이름 */
    record Renamed(Decl decl, List<String> javaParams) {}

    /** 언어판 초안의 설명·요구사항을 그 언어 이름으로 바꾼 새 초안. Java 이거나 바꿀 것이 없으면 그대로 */
    static DevDraftDto localize(DevDraftDto d, SourceLanguage lang) {
        if (lang == SourceLanguage.JAVA || d.requirements() == null) return d;
        List<Decl> decls = declarations(d.files(), lang);
        if (decls.isEmpty()) return d;
        Map<String, Renamed> renamed = new LinkedHashMap<>(); // Java "Class.method" → 언어판 선언
        List<String> requirements = requirements(d.requirements(), decls, lang, renamed);
        if (renamed.isEmpty()) return d;
        List<String> description = d.description() == null ? null : d.description().stream().map(s -> description(s, renamed, lang)).toList();
        return new DevDraftDto(d.title(), d.summary(), d.code(), d.category(), description, requirements, d.answer(), d.files(), d.hiddenTests(),
                d.solution(), d.difficulty(), d.competencies(), d.trapKeywords(), d.wrongFixes(), d.taskFollowUp(), d.altSolutions(), d.judgmentPoints(), d.hiddenFlaws());
    }

    static List<String> requirements(List<String> lines, List<Decl> decls, SourceLanguage lang, Map<String, Renamed> renamed) {
        List<String> out = new ArrayList<>();
        Decl current = null;
        List<String> javaParams = List.of();
        int paramIndex = 0;
        for (String line : lines) {
            if (line == null) { out.add(null); continue; }
            Matcher f = FEATURE.matcher(line.strip());
            if (f.matches()) {
                current = find(decls, f.group(2), f.group(3));
                javaParams = names(split(f.group(4)), SourceLanguage.JAVA);
                paramIndex = 0;
                if (current == null || current.params().size() != javaParams.size()) {
                    current = null;
                    out.add(line);
                    continue;
                }
                renamed.put(f.group(2) + "." + f.group(3), new Renamed(current, javaParams));
                out.add(f.group(1) + "`" + signature(current, lang) + "`" + f.group(5));
                continue;
            }
            Matcher p = PARAM.matcher(line);
            if (current != null && p.matches() && paramIndex < javaParams.size() && javaParams.get(paramIndex).equals(p.group(2))) {
                out.add(p.group(1) + current.paramNames().get(paramIndex) + p.group(3));
                paramIndex++;
                continue;
            }
            current = null;
            out.add(EXAMPLE.matcher(line.strip()).find() ? example(line, renamed, lang) : line);
        }
        return out;
    }

    /** 예시 JSON 줄: 메서드 이름과 매개변수 이름을 바꾼다. Python 은 true/false 값을 True/False 로 */
    private static String example(String line, Map<String, Renamed> renamed, SourceLanguage lang) {
        String out = line;
        for (var e : renamed.entrySet()) {
            String javaMethod = "\"method\":\"" + e.getKey() + "\"";
            if (!out.contains(javaMethod)) continue;
            Decl d = e.getValue().decl();
            out = out.replace(javaMethod, "\"method\":\"" + d.className() + "." + d.name() + "\"");
            List<String> javaNames = e.getValue().javaParams();
            for (int i = 0; i < javaNames.size(); i++) {
                out = out.replace("[\"" + javaNames.get(i) + "\",", "[\"" + d.paramNames().get(i) + "\",");
            }
        }
        if (lang == SourceLanguage.PYTHON) out = out.replace("\"true\"", "\"True\"").replace("\"false\"", "\"False\"");
        return out;
    }

    /** 설명 문장: Class.javaMethod 와 따로 쓴 javaMethod 를 언어판 이름으로 */
    private static String description(String s, Map<String, Renamed> renamed, SourceLanguage lang) {
        if (s == null) return null;
        String out = s;
        for (var e : renamed.entrySet()) {
            Decl d = e.getValue().decl();
            String javaMethod = e.getKey().substring(e.getKey().indexOf('.') + 1);
            String qualified = d.className() + (lang == SourceLanguage.CPP ? "::" : ".") + d.name();
            out = out.replaceAll("(?<![\\w.:])" + Pattern.quote(e.getKey()) + "(?!\\w)", Matcher.quoteReplacement(qualified));
            if (!javaMethod.equals(d.name())) out = out.replaceAll("(?<![\\w.:])" + Pattern.quote(javaMethod) + "(?!\\w)", Matcher.quoteReplacement(d.name()));
        }
        return out;
    }

    private static String signature(Decl d, SourceLanguage lang) {
        String params = String.join(", ", d.params());
        if (lang == SourceLanguage.PYTHON) return d.className() + "." + d.name() + "(" + params + ")" + (d.returns() == null ? "" : " -> " + d.returns());
        return (d.returns() == null || d.returns().isBlank() ? "" : d.returns() + " ") + d.className() + "::" + d.name() + "(" + params + ")";
    }

    private static Decl find(List<Decl> decls, String javaClass, String javaMethod) {
        String c = key(javaClass), m = key(javaMethod);
        return decls.stream().filter(d -> key(d.className()).equals(c) && key(d.name()).equals(m)).findFirst().orElse(null);
    }

    /** 비교 이름: 소문자, 밑줄 뺌(splitPayable · split_payable · register_ → 같은 이름) */
    private static String key(String name) {
        return name.replace("_", "").toLowerCase(Locale.ROOT);
    }

    /** 시작 코드(src/)의 공개 함수 선언. Python 은 클래스 안 def(self 뺌, _로 시작하면 뺌), C++ 은 헤더 클래스 안 선언 */
    static List<Decl> declarations(List<DevDraftDto.FileDraft> files, SourceLanguage lang) {
        List<Decl> out = new ArrayList<>();
        for (var f : files == null ? List.<DevDraftDto.FileDraft>of() : files) {
            if (f == null || f.path() == null || f.content() == null || !f.path().startsWith("src/") || !lang.isSource(f.path())) continue;
            if (lang == SourceLanguage.PYTHON) python(f.content(), out);
            else if (f.path().endsWith(".h") || f.path().endsWith(".hpp")) cpp(f.content(), out);
        }
        return out;
    }

    private static void python(String code, List<Decl> out) {
        List<int[]> classAt = new ArrayList<>();
        List<String> classNames = new ArrayList<>();
        Matcher c = PY_CLASS.matcher(code);
        while (c.find()) { classAt.add(new int[] {c.start()}); classNames.add(c.group(1)); }
        Matcher m = PY_DEF.matcher(code);
        while (m.find()) {
            String owner = owner(classAt, classNames, m.start());
            if (owner == null || m.group(1).startsWith("_")) continue;
            List<String> params = new ArrayList<>(split(m.group(2)));
            if (!params.isEmpty() && (params.getFirst().equals("self") || params.getFirst().equals("cls"))) params.removeFirst();
            out.add(new Decl(owner, m.group(1), params, names(params, SourceLanguage.PYTHON), m.group(3) == null ? null : m.group(3).strip()));
        }
    }

    private static void cpp(String code, List<Decl> out) {
        List<int[]> classAt = new ArrayList<>();
        List<String> classNames = new ArrayList<>();
        Matcher c = CPP_CLASS.matcher(code);
        while (c.find()) { classAt.add(new int[] {c.start()}); classNames.add(c.group(1)); }
        Matcher m = CPP_DECL.matcher(code);
        while (m.find()) {
            String owner = owner(classAt, classNames, m.start());
            String returns = m.group(1).strip().replaceAll("^(?:virtual|static|inline|explicit|\\[\\[nodiscard]])\\s+", "");
            if (owner == null || returns.isEmpty() || returns.equals("return") || m.group(2).equals(owner)) continue;
            List<String> params = split(m.group(3));
            out.add(new Decl(owner, m.group(2), params, names(params, SourceLanguage.CPP), returns));
        }
    }

    private static String owner(List<int[]> at, List<String> names, int pos) {
        String owner = null;
        for (int i = 0; i < at.size(); i++) if (at.get(i)[0] < pos) owner = names.get(i);
        return owner;
    }

    /** 괄호·꺾쇠 밖의 쉼표로 나눈 매개변수 목록 */
    static List<String> split(String params) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (char ch : params.toCharArray()) {
            if (ch == '(' || ch == '[' || ch == '<' || ch == '{') depth++;
            if (ch == ')' || ch == ']' || ch == '>' || ch == '}') depth--;
            if (ch == ',' && depth == 0) { add(out, cur); continue; }
            cur.append(ch);
        }
        add(out, cur);
        return out;
    }

    private static void add(List<String> out, StringBuilder cur) {
        String s = cur.toString().replaceAll("\\s+", " ").strip();
        if (!s.isEmpty()) out.add(s);
        cur.setLength(0);
    }

    /** 매개변수 이름만: Python "name: int = 0" → name, Java·C++ "const Day& from" → from */
    static List<String> names(List<String> params, SourceLanguage lang) {
        List<String> out = new ArrayList<>();
        for (String p : params) {
            String s = p.replaceFirst("\\s*=.*$", "");
            if (lang == SourceLanguage.PYTHON) {
                out.add(s.replaceFirst("\\s*:.*$", "").replace("*", "").strip());
            } else {
                Matcher m = Pattern.compile("([A-Za-z_]\\w*)\\s*(?:\\[\\s*\\])?$").matcher(s.strip());
                out.add(m.find() ? m.group(1) : s.strip());
            }
        }
        return out;
    }
}
