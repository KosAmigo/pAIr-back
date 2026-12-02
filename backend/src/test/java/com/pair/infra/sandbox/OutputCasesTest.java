package com.pair.infra.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class OutputCasesTest {

    private static CodeRunner.RunResult raw(CodeRunner.TestCase... outputs) {
        return new CodeRunner.RunResult(true, List.of(), 0, 0, List.of(outputs), List.of(), 1);
    }

    private static CodeRunner.TestCase output(String name, boolean exitedNormally, String stdout) {
        return new CodeRunner.TestCase(name, exitedNormally, stdout);
    }

    @Test
    void 줄_끝_공백과_마지막_빈_줄과_CRLF는_무시한다() {
        Map<String, String> task = Map.of("cases/a.in", "1", "cases/a.out", "10\r\n20\r\n");
        var r = OutputCases.judge(raw(output("a", true, "10  \n20\n\n")), task, task, false);
        assertThat(r.allPassed()).isTrue();
    }

    @Test
    void 다른_출력과_비정상_종료와_결과_없음은_실패다() {
        Map<String, String> task = Map.of(
                "cases/required_diff.in", "1", "cases/required_diff.out", "1 2",
                "cases/required_crash.in", "2", "cases/required_crash.out", "ok",
                "cases/optional_missing.in", "3", "cases/optional_missing.out", "ok");
        var r = OutputCases.judge(raw(output("required_diff", true, "12"), output("required_crash", false, "ok")), task, task, false);
        assertThat(r.passed()).isZero();
        assertThat(r.failed()).isEqualTo(3);
        assertThat(r.tests()).extracting(CodeRunner.TestCase::name)
                .containsExactly("optional_missing", "required_crash", "required_diff");
        assertThat(r.lines()).isEmpty(); // 숨은 사례는 입력도 기대 출력도 화면에 내지 않는다
    }

    @Test
    void 시간_초과와_실행_오류를_구분해_알려_준다() {
        Map<String, String> task = Map.of(
                "cases/sample_1.in", "1", "cases/sample_1.out", "a",
                "cases/sample_2.in", "2", "cases/sample_2.out", "b",
                "cases/sample_3.in", "3", "cases/sample_3.out", "c");
        var r = OutputCases.judge(raw(
                new CodeRunner.TestCase("sample_1", false, "", 124, null),
                new CodeRunner.TestCase("sample_2", false, "", 1, null),
                output("sample_3", false, "")), task, task, true);
        assertThat(r.tests()).extracting(CodeRunner.TestCase::message).containsExactly(
                "시간 초과", "실행 오류, 종료 코드 1", "실행이 끝나지 않았습니다(오류 또는 시간 초과)");
        assertThat(r.lines()).contains("── sample_1: 불일치 (시간 초과)", "── sample_2: 불일치 (실행 오류, 종료 코드 1)");
    }

    @Test
    void 표준_오류는_그_사례의_실제_출력_아래에_보여_준다() {
        Map<String, String> task = Map.of("cases/sample_1.in", "1", "cases/sample_1.out", "a", "cases/sample_2.in", "2", "cases/sample_2.out", "b");
        var r = OutputCases.judge(raw(
                new CodeRunner.TestCase("sample_1", false, "", 1, "Traceback\nValueError: boom\n"),
                output("sample_2", true, "b")), task, task, true);
        assertThat(r.lines()).containsSubsequence("── sample_1: 불일치 (실행 오류, 종료 코드 1)", "[실제 출력]", "[표준 오류]", "Traceback", "ValueError: boom", "── sample_2: 일치");
    }

    @Test
    void 응시자가_더한_입력은_출력만_보여_주고_세지_않는다() {
        Map<String, String> task = Map.of("cases/sample_1.in", "1", "cases/sample_1.out", "one");
        Map<String, String> sent = Map.of("cases/sample_1.in", "1", "cases/my_1.in", "99");
        var r = OutputCases.judge(raw(output("sample_1", true, "one"), output("my_1", true, "mine")), task, sent, true);
        assertThat(r.tests()).extracting(CodeRunner.TestCase::name).containsExactly("sample_1");
        assertThat(r.lines()).contains("── my_1: 확인용", "mine", "── sample_1: 일치");
    }

    @Test
    void 확인용_입력은_비어_있지_않고_예시와_달라야_센다() {
        Map<String, String> original = Map.of("cases/sample_1.in", "5\n", "cases/my_1.in", "");
        assertThat(OutputCases.addedInputs(original, Map.of("cases/sample_1.in", "5\n", "cases/my_1.in", ""))).isZero();
        assertThat(OutputCases.addedInputs(original, Map.of("cases/my_1.in", "5  \n"))).isZero();
        assertThat(OutputCases.addedInputs(original, Map.of("cases/my_1.in", "6"))).isEqualTo(1);
    }
}
