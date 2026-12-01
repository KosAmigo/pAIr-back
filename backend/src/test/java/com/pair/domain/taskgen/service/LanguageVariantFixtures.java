package com.pair.domain.taskgen.service;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.AltSolution;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.DevDraftDto.HiddenFlaw;
import com.pair.domain.taskgen.dto.DevDraftDto.WrongFix;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.dto.TranslationDto;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 세 언어 출제 테스트용 자료: 같은 작은 과제를 Java·Python·C++ 로 쓴 것과, 코드를 실제로 돌리지 않고 소스 안 표식(FAILS=이름)으로
 * 테스트 실패를 흉내 내는 가짜 실행기. 표식이 있는 소스가 들어가면 그 이름의 테스트가 실패한다.
 */
final class LanguageVariantFixtures {

    private LanguageVariantFixtures() {}

    static TaskGenRequest form() {
        return new TaskGenRequest("DEV", "주문 합계", "합계 계산", "SELF", 20, List.of(), true);
    }

    private static FileDraft f(String path, String content) {
        return new FileDraft(path, content);
    }

    // ── Java 원본 ─────────────────────────────

    static String javaSrc(String marker) {
        return "package shop;\npublic class Price {\n    " + marker + "\n    public static long total(long a, long b) { return a + b; }\n}\n";
    }

    static final String JAVA_PUBLIC = "package shop;\nclass PriceTest {\n    @Test void basicTotal() { assertEquals(30L, Price.total(10L, 20L)); }\n}\n";
    static final String JAVA_HIDDEN = "package shop;\nclass HiddenPriceTest {\n"
            + "    @Test void pointsPerItem() { assertEquals(120L, Price.total(100L, 20L)); }\n"
            + "    @Test void bulkDiscount() { assertEquals(\"ok\", \"ok\"); assertEquals(7L, Price.total(3L, 4L)); }\n}\n";

    static DevDraftDto java() {
        return new DevDraftDto("주문 합계", "합계", "order-total", "기능 구현", List.of("주문 합계를 구한다."), List.of("합계를 돌려준다."), "정답 설명",
                List.of(f("src/shop/Price.java", javaSrc("// FAILS=pointsperitem")), f("test/shop/PriceTest.java", JAVA_PUBLIC), f("NOTES.md", "Price 메모")),
                List.of(f("test/shop/HiddenPriceTest.java", JAVA_HIDDEN)),
                List.of(f("src/shop/Price.java", javaSrc("// fixed"))),
                "쉬움", List.of(), List.of("합계"),
                List.of(new WrongFix("할인을 놓침", List.of(f("src/shop/Price.java", javaSrc("// FAILS=bulkdiscount")))),
                        new WrongFix("둘 다 놓침", List.of(f("src/shop/Price.java", javaSrc("// FAILS=pointsperitem FAILS=bulkdiscount"))))),
                "왜 그렇게 확인했나요?",
                List.of(new AltSolution("다른 구조", List.of(f("src/shop/Price.java", javaSrc("// alt"))))),
                List.of(), List.of(new HiddenFlaw("결함", "테스트", "pointsPerItem")));
    }

    // ── Python 번역 ─────────────────────────────

    static String pySrc(String marker) {
        return marker + "\ndef total(a, b):\n    return a + b\n";
    }

    static final String PY_PUBLIC = "from shop.price import total\n\ndef test_basic_total():\n    assert total(10, 20) == 30\n";
    static final String PY_HIDDEN = "from shop.price import total\n\ndef test_points_per_item():\n    assert total(100, 20) == 120\n\n"
            + "def test_bulk_discount():\n    assert \"ok\" == \"ok\"\n    assert total(3, 4) == 7\n";

    static TranslationDto python() {
        return new TranslationDto(
                List.of(f("src/shop/price.py", pySrc("# FAILS=pointsperitem")), f("test/shop/test_price.py", PY_PUBLIC)),
                List.of(f("test/shop/test_hidden_price.py", PY_HIDDEN)),
                List.of(f("src/shop/price.py", pySrc("# fixed"))),
                List.of(new AltSolution("x", List.of(f("src/shop/price.py", pySrc("# alt"))))),
                List.of(new WrongFix("x", List.of(f("src/shop/price.py", pySrc("# FAILS=bulkdiscount")))),
                        new WrongFix("y", List.of(f("src/shop/price.py", pySrc("# FAILS=pointsperitem FAILS=bulkdiscount"))))));
    }

    // ── C++ 번역 ─────────────────────────────

    static final String CPP_HEADER = "#pragma once\nlong long total(long long a, long long b);\n";

    static String cppSrc(String marker) {
        return "#include \"shop/price.h\"\n" + marker + "\nlong long total(long long a, long long b) { return a + b; }\n";
    }

    static final String CPP_PUBLIC = "#include <gtest/gtest.h>\n#include \"shop/price.h\"\nTEST(PriceTest, BasicTotal) { EXPECT_EQ(total(10, 20), 30); }\n";
    static final String CPP_HIDDEN = "#include <gtest/gtest.h>\n#include \"shop/price.h\"\n"
            + "TEST(HiddenPriceTest, PointsPerItem) { EXPECT_EQ(total(100, 20), 120); }\n"
            + "TEST(HiddenPriceTest, BulkDiscount) { EXPECT_EQ(std::string(\"ok\"), \"ok\"); EXPECT_EQ(total(3, 4), 7); }\n";

    static TranslationDto cpp() {
        return new TranslationDto(
                List.of(f("src/shop/price.h", CPP_HEADER), f("src/shop/price.cpp", cppSrc("// FAILS=pointsperitem")), f("test/shop/price_test.cpp", CPP_PUBLIC)),
                List.of(f("test/shop/hidden_price_test.cpp", CPP_HIDDEN)),
                List.of(f("src/shop/price.cpp", cppSrc("// fixed"))),
                List.of(new AltSolution("x", List.of(f("src/shop/price.cpp", cppSrc("// alt"))))),
                List.of(new WrongFix("x", List.of(f("src/shop/price.cpp", cppSrc("// FAILS=bulkdiscount")))),
                        new WrongFix("y", List.of(f("src/shop/price.cpp", cppSrc("// FAILS=pointsperitem FAILS=bulkdiscount"))))));
    }

    // ── 가짜 실행기 ─────────────────────────────

    private static final Pattern CPP_CASE = Pattern.compile("TEST\\(\\s*(\\w+)\\s*,\\s*(\\w+)\\s*\\)");

    /** 소스에 FAILS=<비교 이름> 이 있으면 그 테스트가 실패한다. 테스트 이름은 실제 실행기처럼 언어마다 다른 모양으로 낸다 */
    static class FakeRunner implements CodeRunner {
        final List<Map<String, String>> runs = new ArrayList<>();

        @Override
        public RunResult run(Map<String, String> sources) {
            runs.add(sources);
            StringBuilder src = new StringBuilder();
            sources.forEach((p, c) -> {
                if (p.startsWith("src/")) src.append(c).append('\n');
            });
            List<TestCase> tests = new ArrayList<>();
            sources.forEach((path, content) -> {
                if (!path.startsWith("test/")) return;
                for (String name : LanguageRuleService.testNames(path, content)) {
                    boolean fails = src.toString().contains("FAILS=" + LanguageRuleService.canonical(name));
                    tests.add(new TestCase(qualified(path, content, name), !fails, fails ? "expected different" : null));
                }
            });
            int failed = (int) tests.stream().filter(t -> !t.passed()).count();
            return new RunResult(true, List.of(), tests.size() - failed, failed, tests, List.of(), 5);
        }

        private static String qualified(String path, String content, String name) {
            SourceLanguage l = LanguageRuleService.languageOfPath(path);
            String stem = LanguageRuleService.stem(path);
            String dir = path.substring("test/".length(), path.lastIndexOf('/')).replace('/', '.');
            return switch (l) {
                case JAVA -> dir + "." + stem + "." + name;
                case PYTHON -> "test." + dir + "." + stem + "." + name;
                case CPP -> {
                    Matcher m = CPP_CASE.matcher(content);
                    String suite = stem;
                    while (m.find()) if (m.group(2).equals(name)) suite = m.group(1);
                    yield suite + "." + name;
                }
            };
        }

        @Override
        public BuildResult build(Map<String, String> sources) {
            return new BuildResult(true, List.of(), List.of(), 1);
        }
    }

    /** 번역 호출을 가짜로 받는 AI: 언어별로 정해 둔 답을 돌려주고, 호출 입력을 기록한다 */
    static class FakeTranslator implements TaskGenAiService {
        final Map<String, List<TranslationDto>> answers = new LinkedHashMap<>();
        final List<String> inputs = new ArrayList<>();

        FakeTranslator reply(String language, TranslationDto... dto) {
            answers.put(language, new ArrayList<>(List.of(dto)));
            return this;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Output<T> generate(String model, String system, String user, Class<T> type) {
            inputs.add(user);
            String language = user.contains("Python 로 옮겨") ? "Python" : "C++";
            List<TranslationDto> list = answers.get(language);
            TranslationDto next = list.size() > 1 ? list.removeFirst() : list.getFirst();
            return new Output<>((T) next, 10, 20);
        }
    }

    static int calls(FakeTranslator ai, String language) {
        return (int) ai.inputs.stream().filter(i -> i.contains(language + " 로 옮겨")).count();
    }
}
