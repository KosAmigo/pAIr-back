package com.pair.infra.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.pair.global.config.PairProperties;

/** 출력 비교형: 세 언어의 진입 파일을 실제 컨테이너에서 입력마다 돌린다(숫자 두 개의 합). 이미지를 새로 빌드해야 한다. */
@Tag("slow")
@EnabledIf("com.pair.infra.sandbox.SandboxRunnerTest#dockerReady")
class SandboxOutputCasesTest {

    private final CodeRunner runner = new SandboxRunner(new PairProperties(null, null, null, null, new PairProperties.Run(60), null, null));

    private static final Map<String, String> TASK = Map.of(
            "cases/sample_1.in", "1 2\n", "cases/sample_1.out", "3\n",
            "cases/sample_2.in", "10 -4\n", "cases/sample_2.out", "6\n");

    private static Map<String, String> program(String language, String operator) {
        return switch (language) {
            case "java" -> Map.of("src/Main.java", """
                    public class Main {
                        public static void main(String[] args) {
                            var in = new java.util.Scanner(System.in);
                            System.out.println(in.nextInt() %s in.nextInt());
                        }
                    }
                    """.formatted(operator));
            case "python" -> Map.of(
                    "src/shop/calc.py", "def calc(a, b):\n    return a " + operator + " b\n",
                    "src/main.py", "from shop.calc import calc\na, b = map(int, input().split())\nprint(calc(a, b))\n");
            default -> Map.of("src/main.cpp", """
                    #include <iostream>
                    int main() { int a, b; std::cin >> a >> b; std::cout << a %s b << std::endl; }
                    """.formatted(operator));
        };
    }

    private static Map<String, String> withInputs(Map<String, String> program) {
        Map<String, String> sources = new HashMap<>(program);
        TASK.forEach((k, v) -> {
            if (OutputCases.isInput(k)) sources.put(k, v);
        });
        return sources;
    }

    @ParameterizedTest
    @CsvSource({ "java", "python", "cpp" })
    void 맞는_코드는_모두_일치하고_틀린_코드는_불일치다(String language) {
        Map<String, String> right = withInputs(program(language, "+"));
        var ok = OutputCases.judge(runner.run(right), TASK, right, true);
        ok.lines().forEach(System.out::println);
        assertThat(ok.compiled()).isTrue();
        assertThat(ok.passed()).isEqualTo(2);
        assertThat(ok.failed()).isZero();

        Map<String, String> wrong = withInputs(program(language, "-"));
        var bad = OutputCases.judge(runner.run(wrong), TASK, wrong, true);
        assertThat(bad.passed()).isZero();
        assertThat(bad.failed()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({ "java", "python", "cpp" })
    void 빌드는_컴파일만_한다(String language) {
        var r = runner.build(withInputs(program(language, "+")));
        r.lines().forEach(System.out::println);
        assertThat(r.compiled()).isTrue();
    }

    @org.junit.jupiter.api.Test
    void 끝나지_않는_입력은_실패로_끝난다_그리고_기대_출력_파일은_컨테이너에_없다() {
        Map<String, String> sources = withInputs(Map.of("src/main.py", """
                import os, sys
                if sys.stdin.read().startswith('1 '):
                    while True:
                        pass
                print(sorted(os.listdir('/workspace/src/cases')))
                """));
        sources.put("cases/sample_1.out", "3\n"); // 실수로 보내도 쓰지 않는다
        var r = runner.run(sources);
        var judged = OutputCases.judge(r, TASK, sources, true);
        assertThat(judged.failed()).isEqualTo(2);
        assertThat(judged.lines()).anyMatch(l -> l.contains("['sample_1.in', 'sample_2.in']"));
    }

    @org.junit.jupiter.api.Test
    void 시간_초과가_세_번_나면_남은_사례는_돌리지_않는다() {
        Map<String, String> sources = new HashMap<>(Map.of("src/main.py", "while True:\n    pass\n"));
        for (int i = 1; i <= 6; i++) sources.put("cases/c" + i + ".in", i + "\n");
        var r = runner.run(sources);
        assertThat(r.tests()).hasSize(3).allSatisfy(t -> assertThat(t.exitCode()).isEqualTo(124));
        assertThat(r.lines()).anyMatch(l -> l.contains("남은 사례는 실행하지 않았습니다"));
        assertThat(r.millis()).isLessThan(25_000);
    }

    @org.junit.jupiter.api.Test
    void 시간_초과가_두_번만_나면_나머지_사례는_끝까지_돌린다() {
        Map<String, String> sources = new HashMap<>(Map.of("src/main.py", """
                n = int(input())
                if n <= 2:
                    while True:
                        pass
                print(n)
                """));
        for (int i = 1; i <= 5; i++) sources.put("cases/c" + i + ".in", i + "\n");
        var r = runner.run(sources);
        assertThat(r.tests()).hasSize(5);
        assertThat(r.tests().stream().filter(t -> Integer.valueOf(124).equals(t.exitCode()))).hasSize(2);
        assertThat(r.tests().stream().filter(t -> Integer.valueOf(0).equals(t.exitCode()))).hasSize(3);
    }

    @ParameterizedTest
    @CsvSource({ "java", "python" })
    void 오류로_끝난_사례는_표준_오류를_사례_아래에_서버_경로_없이_보여_준다(String language) {
        Map<String, String> crash = new HashMap<>(language.equals("java")
                ? Map.of("src/Main.java", "public class Main { public static void main(String[] a) { throw new IllegalStateException(\"boom\"); } }\n")
                : Map.of("src/main.py", "raise ValueError('boom')\n"));
        TASK.forEach((k, v) -> {
            if (OutputCases.isInput(k)) crash.put(k, v);
        });
        var r = OutputCases.judge(runner.run(crash), TASK, crash, true);
        String all = String.join("\n", r.lines());
        assertThat(all).doesNotContain("/workspace").doesNotContain("(표준 오류)");
        assertThat(r.lines()).containsSubsequence("── sample_1: 불일치 (실행 오류, 종료 코드 1)", "[실제 출력]", "[표준 오류]");
        assertThat(all).contains("boom");
    }
}
