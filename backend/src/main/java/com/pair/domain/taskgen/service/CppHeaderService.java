package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.GenTextService.nz;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * C++ 번역본의 풀이 묶음(정답·다른 풀이·오답)에서 .cpp 의 멤버 함수 정의가 헤더 선언과 맞는지 컴파일 전에 본다
 * (g36 parcel-ledger-settlement: 다른 풀이가 .cpp 의 생성자 인자만 바꾸고 .h 는 안 바꿔 3번 모두 컴파일 실패).
 * 묶음에 같은 경로의 .h 가 있으면 그것을, 없으면 시작 코드의 .h 를 기준으로 한다. 어긋나면 번역을 다시 하게 하는 실패를 돌려준다.
 */
final class CppHeaderService {

    static final String CHECK = "C++ 헤더 짝";

    /** Class::name(params) 꼴의 정의(생성자·소멸자 포함). 줄 첫머리의 반환형은 보지 않는다 */
    private static final Pattern DEFINITION = Pattern.compile("(?m)\\b(\\w+)::(~?\\w+)\\s*\\(([^()]*)\\)\\s*(?:const\\s*)?(?:noexcept\\s*)?(?::|\\{|\\n\\s*\\{)");
    private static final Pattern CALL_LIKE = Pattern.compile("(\\w+)\\s*\\(([^()]*)\\)");

    private CppHeaderService() {}

    static GenCheckResultDto check(DevDraftDto cpp) {
        Map<String, String> startHeaders = new LinkedHashMap<>();
        nz(cpp.files()).stream().filter(f -> f != null && f.path() != null && f.content() != null && f.path().endsWith(".h")).forEach(f -> startHeaders.put(f.path(), f.content()));
        List<String> problems = new ArrayList<>();
        bundle("정답", cpp.solution(), startHeaders, problems);
        int i = 0;
        for (var a : nz(cpp.altSolutions())) bundle("다른 풀이 " + ++i, a == null ? null : a.files(), startHeaders, problems);
        i = 0;
        for (var w : nz(cpp.wrongFixes())) bundle("오답 " + ++i, w == null ? null : w.files(), startHeaders, problems);
        if (problems.isEmpty()) return new GenCheckResultDto(CHECK, true, "풀이 묶음의 .cpp 정의가 헤더 선언과 맞습니다.");
        return new GenCheckResultDto(CHECK, false, String.join(" / ", problems)
                + " (선언이 바뀌면 같은 이름의 .h 도 그 묶음에 함께 내야 합니다. 또는 시작 코드 헤더의 선언을 그대로 따릅니다)");
    }

    private static void bundle(String label, List<DevDraftDto.FileDraft> files, Map<String, String> startHeaders, List<String> problems) {
        Map<String, String> headers = new LinkedHashMap<>(startHeaders);
        nz(files).stream().filter(f -> f != null && f.path() != null && f.content() != null && f.path().endsWith(".h")).forEach(f -> headers.put(f.path(), f.content()));
        for (var f : nz(files)) {
            if (f == null || f.path() == null || f.content() == null || !f.path().endsWith(".cpp")) continue;
            String header = headers.get(f.path().substring(0, f.path().length() - 4) + ".h");
            if (header == null) continue;
            Matcher m = DEFINITION.matcher(f.content());
            while (m.find()) {
                if (!declared(header, m.group(2), types(m.group(3)))) {
                    problems.add(label + " " + f.path() + ": " + m.group(1) + "::" + m.group(2) + "(" + m.group(3).strip() + ") 와 맞는 선언이 헤더에 없습니다");
                }
            }
        }
    }

    private static boolean declared(String header, String name, String params) {
        Matcher m = CALL_LIKE.matcher(header);
        while (m.find()) {
            if (m.group(1).equals(name) && types(m.group(2)).equals(params)) return true;
        }
        return false;
    }

    /** 매개변수 목록을 이름·기본값 없이 타입만 이어 붙인 글로 만든다(공백 제거) */
    static String types(String params) {
        if (params.isBlank() || params.strip().equals("void")) return "";
        StringBuilder sb = new StringBuilder();
        for (String p : params.split(",")) {
            String t = p.replaceAll("=.*", "").strip();
            String[] tokens = t.split("\\s+");
            if (tokens.length >= 2 && tokens[tokens.length - 1].matches("[A-Za-z_]\\w*") && !tokens[tokens.length - 1].matches("const|unsigned|long|int|short|char|double|float|bool")) {
                t = String.join(" ", java.util.Arrays.copyOf(tokens, tokens.length - 1));
            } else {
                t = String.join(" ", tokens);
            }
            if (t.matches(".*[&*]\\s*[A-Za-z_]\\w*$")) t = t.replaceAll("\\s*[A-Za-z_]\\w*$", ""); // "const T& x" 의 이름 (이미 위에서 처리되나 "T &x" 꼴 대비)
            sb.append(t.replaceAll("\\s+", "")).append(',');
        }
        return sb.toString();
    }
}
