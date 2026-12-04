package com.pair.infra.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import com.pair.global.config.PairProperties;

/** Python·C++ 테스트용 과제(할인 경계값 버그)를 실제 컨테이너에서 돌린다. 이미지를 새로 빌드해야 한다. */
@Tag("slow")
@EnabledIf("com.pair.infra.sandbox.SandboxRunnerTest#dockerReady")
class SandboxLanguageTest {

    private final CodeRunner runner = new SandboxRunner(new PairProperties(null, null, null, null, new PairProperties.Run(60), null, null));

    private static final String PY_BUG = """
            def discounted(total):
                if total > 10000:
                    return total - 1000
                return total
            """;
    private static final String PY_TEST = """
            from shop.discount import discounted

            def test_required_over():
                assert discounted(20000) == 19000

            def test_required_boundary():
                assert discounted(10000) == 9000
            """;

    private static final String CPP_HEADER = """
            #pragma once
            int discounted(int total);
            """;
    private static final String CPP_BUG = """
            #include "shop/discount.h"
            int discounted(int total) {
                if (total > 10000) return total - 1000;
                return total;
            }
            """;
    private static final String CPP_TEST = """
            #include <gtest/gtest.h>
            #include "shop/discount.h"
            TEST(DiscountTest, required_over) { EXPECT_EQ(discounted(20000), 19000); }
            TEST(DiscountTest, required_boundary) { EXPECT_EQ(discounted(10000), 9000); }
            """;

    private static Map<String, String> python(String code) {
        return Map.of("src/shop/discount.py", code, "hidden/test/test_discount.py", PY_TEST);
    }

    private static Map<String, String> cpp(String code) {
        return Map.of("src/shop/discount.h", CPP_HEADER, "src/shop/discount.cpp", code, "hidden/test/discount_test.cpp", CPP_TEST);
    }

    private static void assertCounts(CodeRunner.RunResult r, int passed, int failed) {
        r.lines().forEach(System.out::println);
        assertTrue(r.compiled());
        assertEquals(List.of(passed, failed), List.of(r.passed(), r.failed()));
        assertTrue(r.tests().stream().allMatch(t -> t.name().contains("required_")));
    }

    @Test
    void python_bugFailsAndFixPasses() {
        assertCounts(runner.run(python(PY_BUG)), 1, 1);
        assertCounts(runner.run(python(PY_BUG.replace("> 10000", ">= 10000"))), 2, 0);
    }

    @Test
    void cpp_bugFailsAndFixPasses() {
        assertCounts(runner.run(cpp(CPP_BUG)), 1, 1);
        assertCounts(runner.run(cpp(CPP_BUG.replace("> 10000", ">= 10000"))), 2, 0);
    }

    @Test
    void python_syntaxError_reportsLocation() {
        CodeRunner.BuildResult r = runner.build(Map.of("src/shop/discount.py", "def broken(:\n    pass\n"));
        r.lines().forEach(System.out::println);
        assertFalse(r.compiled());
        assertEquals("src/shop/discount.py", r.diagnostics().getFirst().file());
        assertEquals(1, r.diagnostics().getFirst().line());
    }

    @Test
    void python_undefinedName_failsTheBuildButUnusedImportDoesNot() {
        CodeRunner.BuildResult r = runner.build(Map.of("src/shop/discount.py", "import os\n\nasd\n\ndef f():\n    return missing\n"));
        r.lines().forEach(System.out::println);
        assertFalse(r.compiled());
        assertEquals(List.of(3L, 1L), List.of(r.diagnostics().getFirst().line(), r.diagnostics().getFirst().column()));
        assertEquals(2, r.diagnostics().size());
        assertTrue(runner.check(Map.of("src/shop/discount.py", "import os\n\ndef f(x):\n    return [i for i in x]\n")).compiled());
    }

    @Test
    void cpp_compileError_reportsLocation() {
        CodeRunner.BuildResult r = runner.build(Map.of("src/shop/discount.cpp", "int f() {\n    return missing;\n}\n"));
        r.lines().forEach(System.out::println);
        assertFalse(r.compiled());
        var d = r.diagnostics().getFirst();
        assertEquals(List.of("src/shop/discount.cpp", 2L, 12L), List.of(d.file(), d.line(), d.column()));
    }

    @Test
    void cpp_check_reportsTheSameLocationAsBuild() {
        Map<String, String> broken = Map.of("src/shop/discount.cpp", "int f() {\n    return missing;\n}\n");
        var d = runner.check(broken).diagnostics().getFirst();
        assertEquals(List.of("src/shop/discount.cpp", 2L, 12L), List.of(d.file(), d.line(), d.column()));
        assertTrue(runner.check(Map.of("src/shop/discount.cpp", "int f() { return 1; }\n")).compiled());
    }

    @Test
    void cpp_crash_isReportedAsFailure() {
        CodeRunner.RunResult r = runner.run(cpp("#include <cstdlib>\nint discounted(int) { std::abort(); }\n"));
        r.lines().forEach(System.out::println);
        assertTrue(r.compiled());
        assertEquals(0, r.passed());
        assertTrue(r.failed() > 0 && r.tests().isEmpty());
    }
}
