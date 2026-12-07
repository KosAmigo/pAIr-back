package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * C++ 번역본의 파일을 코드가 다듬는다(모델이 번역한 뒤).
 * 1) 파일 이름 규칙을 하나로: 모델이 필요한 파일은 snake_case, 관련 적은 파일은 PascalCase 로 써서 이름만 보고 필요한 파일이 가려졌다. 모두 snake_case 로 바꾸고 #include 도 맞춘다.
 *    코드가 정한 경로(Main 이 부르는 헤더, 날짜 헤더)는 그대로 둔다.
 * 2) 날짜·시각 타입을 쓰는 헤더에 날짜 헤더 include 를 넣는다(빠뜨리면 'Date' does not name a type 으로 컴파일 실패).
 */
final class CppNameService {

    private static final Pattern INCLUDE = Pattern.compile("(#include\\s+\")([^\"]+)(\")");

    private CppNameService() {}

    /** 번역한 파일들과 풀이(solution)에 이름·include 정리를 적용한다. 돌려주는 목록은 [files, solution] */
    static List<List<FileDraft>> fixed(List<FileDraft> files, List<FileDraft> solution, CommandListDto list) {
        Set<String> keep = new HashSet<>();
        keep.add("src/main.cpp");
        if (list.cppHeader() != null) keep.add("src/" + list.cppHeader());
        if (list.cppDateHeader() != null) keep.add("src/" + list.cppDateHeader());
        Map<String, String> renames = renames(files, solution, keep);
        List<FileDraft> f = apply(files, renames, list);
        List<FileDraft> s = apply(solution, renames, list);
        return List.of(f, s);
    }

    /**
     * 날짜 헤더(Date, DateTime 정의)는 서버가 만든다. 모델이 같은 경로로 낸 파일은 버리고(두 호출이 각각 만들어 겹치거나 DateTime 이 빠지는 일을 막는다),
     * 날짜 헤더 경로(cppDateHeader)가 없는 과제에는 넣지 않는다. 경로가 있으면 날짜 인자 유무와 상관없이 만든다(인자에는 날짜가 없어도 클래스 안에서 날짜를 쓰는 과제가 있다).
     * 모델이 헤더 이름만 보고 다른 경로로 include 한 것("date.h", "다른폴더/date.h")은 진짜 경로로 고친다. 돌려주는 목록은 [files, solution]
     */
    static List<List<FileDraft>> withServerDateHeader(List<FileDraft> files, List<FileDraft> solution, CommandListDto list) {
        String header = list.cppDateHeader();
        if (header == null) return List.of(nz(files), nz(solution));
        String path = "src/" + header;
        List<FileDraft> f = new ArrayList<>(nz(files).stream().filter(d -> d == null || !path.equals(d.path())).toList());
        List<FileDraft> s = nz(solution).stream().filter(d -> d == null || !path.equals(d.path())).toList();
        Set<String> existing = new HashSet<>();
        for (var x : List.of(f, s)) for (var d : x) if (d != null && d.path() != null) existing.add(d.path());
        f = new ArrayList<>(f.stream().map(d -> withDateIncludeFixed(d, header, existing)).toList());
        s = s.stream().map(d -> withDateIncludeFixed(d, header, existing)).toList();
        f.add(new FileDraft(path, dateHeaderSource(list)));
        return List.of(f, s);
    }

    /** 파일 안의 #include "…/date.h" 가운데 실제 파일이 없고 이름만 날짜 헤더와 같은 것을 진짜 경로로 바꾼다 */
    private static FileDraft withDateIncludeFixed(FileDraft d, String header, Set<String> existing) {
        if (d == null || d.content() == null) return d;
        String name = header.substring(header.lastIndexOf('/') + 1);
        Matcher m = INCLUDE.matcher(d.content());
        StringBuilder sb = new StringBuilder();
        boolean changed = false;
        while (m.find()) {
            String target = m.group(2);
            String base = target.substring(target.lastIndexOf('/') + 1);
            if (base.equals(name) && !target.equals(header) && !existing.contains("src/" + target)) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + header + m.group(3)));
                changed = true;
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group()));
            }
        }
        if (!changed) return d;
        m.appendTail(sb);
        return new FileDraft(d.path(), sb.toString());
    }

    /** Date(y, m, d)와 DateTime(y, m, d, h, min). 멤버 순서는 Main 의 집합 초기화({y, m, d})와 같고, 같음과 크기 비교 연산자를 갖는다 */
    static String dateHeaderSource(CommandListDto list) {
        String date = list.cppDateType() == null ? "Date" : list.cppDateType();
        String dateTime = list.cppDateTimeType() == null ? "DateTime" : list.cppDateTimeType();
        return """
                #pragma once
                #include <compare>

                struct @@DATE@@ {
                    int y;
                    int m;
                    int d;
                    bool operator==(const @@DATE@@&) const = default;
                    auto operator<=>(const @@DATE@@&) const = default;
                };

                struct @@DATETIME@@ {
                    int y;
                    int m;
                    int d;
                    int h;
                    int min;
                    bool operator==(const @@DATETIME@@&) const = default;
                    auto operator<=>(const @@DATETIME@@&) const = default;
                };
                """.replace("@@DATETIME@@", dateTime).replace("@@DATE@@", date);
    }

    /** 옛 경로 → 새 경로. 밑줄 없이 대문자가 섞인 이름만 snake_case 로, 이미 있는 이름과 겹치면 그대로 둔다 */
    static Map<String, String> renames(List<FileDraft> files, List<FileDraft> solution, Set<String> keep) {
        Set<String> all = new HashSet<>();
        List<String> paths = new ArrayList<>();
        for (var x : List.of(nz(files), nz(solution))) for (var d : x) {
            if (d == null || d.path() == null) continue;
            all.add(d.path());
            if (!paths.contains(d.path())) paths.add(d.path());
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String p : paths) {
            if (keep.contains(p) || !p.startsWith("src/") || !(p.endsWith(".h") || p.endsWith(".cpp") || p.endsWith(".hpp"))) continue;
            int slash = p.lastIndexOf('/');
            int dot = p.lastIndexOf('.');
            String stem = p.substring(slash + 1, dot);
            if (stem.equals(stem.toLowerCase(java.util.Locale.ROOT))) continue;
            String np = p.substring(0, slash + 1) + OutputMainService.snake(stem) + p.substring(dot);
            if (all.contains(np) || out.containsValue(np)) continue;
            out.put(p, np);
        }
        return out;
    }

    private static List<FileDraft> apply(List<FileDraft> files, Map<String, String> renames, CommandListDto list) {
        List<FileDraft> out = new ArrayList<>();
        Set<String> paths = new HashSet<>();
        for (var d : nz(files)) if (d != null && d.path() != null) paths.add(d.path());
        for (var d : nz(files)) {
            if (d == null || d.path() == null || d.content() == null) {
                if (d != null) out.add(d);
                continue;
            }
            String content = includesRenamed(d.content(), renames);
            String path = renames.getOrDefault(d.path(), d.path());
            content = withDateInclude(path, content, paths, list);
            out.add(new FileDraft(path, content));
        }
        return out;
    }

    private static String includesRenamed(String content, Map<String, String> renames) {
        if (renames.isEmpty()) return content;
        Matcher m = INCLUDE.matcher(content);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String target = renames.get("src/" + m.group(2));
            String path = target == null ? m.group(2) : target.substring("src/".length());
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + path + m.group(3)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** 날짜·시각 타입 이름을 쓰는 헤더(짝 헤더가 없는 .cpp 포함)에 날짜 헤더 include 가 없으면 넣는다 */
    static String withDateInclude(String path, String content, Set<String> paths, CommandListDto list) {
        String header = list.cppDateHeader();
        if (header == null || path.equals("src/" + header) || path.equals("src/main.cpp") || !path.startsWith("src/")) return content;
        boolean isHeader = path.endsWith(".h") || path.endsWith(".hpp");
        boolean isSource = path.endsWith(".cpp");
        if (!isHeader && !(isSource && !paths.contains(path.substring(0, path.length() - 4) + ".h"))) return content;
        String dateType = list.cppDateType() == null ? "Date" : list.cppDateType();
        String dateTimeType = list.cppDateTimeType() == null ? "DateTime" : list.cppDateTimeType();
        if (!Pattern.compile("\\b(" + Pattern.quote(dateType) + "|" + Pattern.quote(dateTimeType) + ")\\b").matcher(content).find()) return content;
        String include = "#include \"" + header + "\"";
        if (content.contains(include)) return content;
        String nl = content.contains("\r\n") ? "\r\n" : "\n";
        int at = 0;
        Matcher pragma = Pattern.compile("(?m)^#pragma once[^\\n]*\\n").matcher(content);
        if (pragma.find()) at = pragma.end();
        Matcher inc = INCLUDE.matcher(content);
        int lastInclude = -1;
        while (inc.find()) lastInclude = content.indexOf('\n', inc.end()) + 1;
        if (lastInclude > 0) at = Math.max(at, lastInclude);
        return content.substring(0, at) + include + nl + content.substring(at);
    }
}
