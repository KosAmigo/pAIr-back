package com.pair.infra.sandbox;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 출력 비교형 과제: {@code cases/이름.in} 을 표준 입력으로 넣어 진입 파일(Main.java, main.py, main.cpp)을 실행하고,
 * 표준 출력이 {@code cases/이름.out} 과 같은지 본다. 과제 파일에 {@code cases/*.in} 이 있으면 이 방식이다.
 * <p>
 * 기대 출력은 실행 컨테이너에 넣지 않는다(응시자 코드가 읽어서 그대로 낼 수 있다). 실행기는 입력마다
 * {@code TestCase(이름, 정상 종료, 표준 출력)} 을 주고, 비교는 여기서 한다.
 */
public final class OutputCases {

    private static final String DIR = "cases/";
    private static final String IN = ".in";

    private OutputCases() {}

    public static boolean isInput(String path) {
        return path.startsWith(DIR) && path.endsWith(IN);
    }

    /** cases/sample_1.in → sample_1 */
    public static String caseName(String path) {
        return path.substring(DIR.length(), path.length() - IN.length());
    }

    /** 출력 비교형 과제에서 응시자가 고치지 못하는 파일: 진입 파일(Main) 세 언어와 공개 사례. 응시자 확인용 입력(cases/my_…)은 고칠 수 있다 */
    public static boolean isFixed(String path) {
        if (path.equals("src/Main.java") || path.equals("src/main.py") || path.equals("src/main.cpp")) return true;
        return path.startsWith(DIR) && !path.startsWith(DIR + "my_");
    }

    /** 업무 자료(이슈, 로그, 데이터, 문서 등): src/·cases/ 밖의 파일. 응시자는 읽기만 하고 고치지 못한다 */
    public static boolean isMaterial(String path) {
        return !path.startsWith("src/") && !path.startsWith(DIR) && !path.startsWith("test/") && !path.startsWith("_gen/");
    }

    public static boolean isOutputTask(Collection<String> paths) {
        return paths.stream().anyMatch(OutputCases::isInput);
    }

    /**
     * 실행 결과를 채점 결과로 바꾼다. 기대 출력이 있는 사례만 통과·실패로 세고, 응시자가 더한 입력은 출력만 보여 준다.
     *
     * @param raw    실행기가 준 결과
     * @param graded 채점 기준 과제 파일: 사례의 .in 과 .out (공개 파일 또는 숨은 파일)
     * @param sent   실행기에 보낸 파일
     * @param echo   입력·기대 출력·실제 출력을 실행 화면에 보여 줄지 (숨은 사례는 false)
     */
    public static CodeRunner.RunResult judge(CodeRunner.RunResult raw, Map<String, String> graded, Map<String, String> sent,
            boolean echo) {
        if (!raw.compiled()) return raw;
        Map<String, CodeRunner.TestCase> outputs = raw.tests().stream()
                .collect(Collectors.toMap(CodeRunner.TestCase::name, t -> t, (a, b) -> a));
        List<String> lines = new ArrayList<>(raw.lines());
        List<CodeRunner.TestCase> tests = new ArrayList<>();
        new TreeMap<>(sent).forEach((path, input) -> {
            if (!isInput(path)) return;
            String name = caseName(path);
            String expected = graded.containsKey(path) ? graded.get(DIR + name + ".out") : null;
            CodeRunner.TestCase out = outputs.get(name);
            String actual = out == null ? "" : out.message();
            boolean ran = out != null && out.passed();
            String failure = ran ? null : failureOf(out);
            String verdict = "확인용";
            if (expected != null) {
                boolean same = ran && normalize(actual).equals(normalize(expected));
                verdict = same ? "일치" : "불일치";
                tests.add(new CodeRunner.TestCase(name, same, same ? null : ran ? "출력이 다릅니다." : failure));
            }
            if (!echo) return;
            lines.add("── " + name + ": " + verdict + (ran ? "" : " (" + failure + ")"));
            block(lines, "입력", input);
            if (expected != null) block(lines, "기대 출력", expected);
            block(lines, "실제 출력", actual);
            if (out != null && out.stderr() != null && !out.stderr().isBlank()) block(lines, "표준 오류", out.stderr());
        });
        int passed = (int) tests.stream().filter(CodeRunner.TestCase::passed).count();
        return new CodeRunner.RunResult(true, lines, passed, tests.size() - passed, tests, raw.diagnostics(), raw.millis());
    }

    /** 응시자가 직접 넣은 확인용 입력 수: 비어 있지 않고 원래 과제의 어떤 입력과도 다른 {@code cases/*.in} */
    public static long addedInputs(Map<String, String> original, Map<String, String> current) {
        Set<String> given = new HashSet<>();
        original.forEach((k, v) -> {
            if (isInput(k)) given.add(normalize(v));
        });
        return current.entrySet().stream()
                .filter(e -> isInput(e.getKey()) && !e.getValue().isBlank() && !given.contains(normalize(e.getValue())))
                .count();
    }

    /** 컨테이너 안 {@code timeout} 이 제한 시간을 넘긴 프로그램을 끝냈을 때의 종료 코드 */
    private static final int TIMEOUT_EXIT = 124;

    /** 정상 종료하지 못한 사례의 이유. 시간 초과와 실행 오류를 가른다 */
    private static String failureOf(CodeRunner.TestCase out) {
        Integer exit = out == null ? null : out.exitCode();
        if (exit == null) return "실행이 끝나지 않았습니다(오류 또는 시간 초과)";
        if (exit == TIMEOUT_EXIT) return "시간 초과";
        return "실행 오류, 종료 코드 " + exit;
    }

    /** 줄 끝 공백, 마지막 빈 줄, 줄바꿈 방식(CRLF)은 무시한다 */
    static String normalize(String s) {
        return s.replace("\r\n", "\n").lines().map(String::stripTrailing).collect(Collectors.joining("\n")).stripTrailing();
    }

    private static void block(List<String> lines, String title, String text) {
        lines.add("[" + title + "]");
        List<String> body = text.lines().toList();
        lines.addAll(body.subList(0, Math.min(body.size(), 40)));
        if (body.size() > 40) lines.add("… (" + (body.size() - 40) + "줄 생략)");
    }
}
