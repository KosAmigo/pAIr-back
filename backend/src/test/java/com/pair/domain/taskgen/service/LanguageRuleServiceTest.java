package com.pair.domain.taskgen.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.TranslationDto;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.List;
import org.junit.jupiter.api.Test;

class LanguageRuleServiceTest {

    private static com.pair.domain.taskgen.dto.BlueprintDto blueprint(String title, String summary, String scenario) {
        return new com.pair.domain.taskgen.dto.BlueprintDto(title, summary, "pass", "기능 구현", List.of(), scenario, List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), null, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    @Test
    void blueprintWithLanguageNameInTitleSummaryScenarioIsSentBack() {
        assertEquals(List.of(), LanguageRuleService.languageNameProblems(blueprint("시설 점검 배정", "점검 요청을 배정한다", "업무일별로 배정한다")));
        List<String> bad = LanguageRuleService.languageNameProblems(blueprint("Java 점검 배정", "점검 요청을 Python으로 배정한다", "C++ 로 구현한다"));
        assertEquals(3, bad.size());
        assertTrue(bad.get(0).contains("제목") && bad.get(1).contains("요약") && bad.get(2).contains("상황"));
    }

    @Test
    void languageNamesAreRemovedFromTopicSentences() {
        assertEquals("배정하는 기능을 구현한다", LanguageRuleService.withoutLanguageName("배정하는 Java 기능을 구현한다"));
        assertEquals("계산기를 만든다", LanguageRuleService.withoutLanguageName("Java로 계산기를 만든다"));
        assertEquals("계산기를 만든다", LanguageRuleService.withoutLanguageName("파이썬으로 계산기를 만든다"));
        assertEquals("정산", LanguageRuleService.withoutLanguageName("C++ 정산"));
        assertEquals("JavaScript 정산", LanguageRuleService.withoutLanguageName("JavaScript 정산"));
        assertEquals("자바스크립트 정산", LanguageRuleService.withoutLanguageName("자바스크립트 정산"));
        assertEquals("쿠폰 할인을 계산한다", LanguageRuleService.withoutLanguageName("쿠폰 할인을 계산한다"));
    }

    @Test
    void testNameConventionsMapToTheSameName() {
        // pointsPerItem ↔ test_points_per_item ↔ TEST(…, PointsPerItem)
        String java = LanguageRuleService.canonical("shop.PriceTest.pointsPerItem()");
        assertEquals("pointsperitem", java);
        assertEquals(java, LanguageRuleService.canonical("test.shop.test_price.test_points_per_item"));
        assertEquals(java, LanguageRuleService.canonical("PriceTest.PointsPerItem"));
        assertEquals("rounding", LanguageRuleService.canonical("test_rounding[1-2]"));
    }

    @Test
    void testNamesAreReadPerLanguage() {
        assertEquals(List.of("pointsPerItem", "bulkDiscount"), LanguageRuleService.testNames("test/shop/HiddenPriceTest.java", LanguageVariantFixtures.JAVA_HIDDEN));
        assertEquals(List.of("test_points_per_item", "test_bulk_discount"), LanguageRuleService.testNames("test/shop/test_hidden_price.py", LanguageVariantFixtures.PY_HIDDEN));
        assertEquals(List.of("PointsPerItem", "BulkDiscount"), LanguageRuleService.testNames("test/shop/hidden_price_test.cpp", LanguageVariantFixtures.CPP_HIDDEN));
    }

    @Test
    void draftLanguageAndPathRulesFollowExtensions() {
        assertEquals(SourceLanguage.JAVA, LanguageRuleService.of(LanguageVariantFixtures.java()));
        DevDraftDto py = TranslationService.assemble(LanguageVariantFixtures.java(), LanguageVariantFixtures.python());
        assertEquals(SourceLanguage.PYTHON, LanguageRuleService.of(py));
        assertNull(DevRunService.formatProblem(py), "Python 과제의 경로는 형식 검사를 통과한다");
        DevDraftDto cpp = TranslationService.assemble(LanguageVariantFixtures.java(), LanguageVariantFixtures.cpp());
        assertEquals(SourceLanguage.CPP, LanguageRuleService.of(cpp));
        assertNull(DevRunService.formatProblem(cpp));
        assertTrue(LanguageRuleService.path(SourceLanguage.CPP).matcher("src/shop/price.h").matches());
        assertFalse(LanguageRuleService.path(SourceLanguage.PYTHON).matcher("src/shop/Price.java").matches());
    }

    @Test
    void pythonDraftWithJavaPathFailsTheFormatCheck() {
        TranslationDto t = LanguageVariantFixtures.python();
        DevDraftDto mixed = TranslationService.assemble(LanguageVariantFixtures.java(), new TranslationDto(
                List.of(t.files().getFirst(), new DevDraftDto.FileDraft("test/shop/PriceTest.java", "x")), t.hiddenTests(), t.solution(), t.altSolutions(), t.wrongFixes()));
        assertNotNull(DevRunService.formatProblem(mixed));
    }

    @Test
    void hintCommentsUseTheLanguageCommentSymbol() {
        assertTrue(LanguageRuleService.hint(SourceLanguage.PYTHON).matcher("x = 1  # 여기에 버그가 있다").find());
        assertFalse(LanguageRuleService.hint(SourceLanguage.PYTHON).matcher("// 버그").find());
        assertTrue(LanguageRuleService.hint(SourceLanguage.CPP).matcher("// TODO fix").find());
    }

    @Test
    void hiddenTestFilterWorksForEachLanguage() {
        DevDraftDto java = LanguageVariantFixtures.java();
        var isHidden = LanguageRuleService.isHiddenTest(java);
        assertTrue(isHidden.test("shop.HiddenPriceTest.pointsPerItem"));
        assertFalse(isHidden.test("shop.PriceTest.basicTotal"));
        var cppHidden = LanguageRuleService.isHiddenTest(TranslationService.assemble(java, LanguageVariantFixtures.cpp()));
        assertTrue(cppHidden.test("HiddenPriceTest.PointsPerItem")); // C++ 는 결과의 스위트 이름이 파일 이름과 다르다
        assertFalse(cppHidden.test("PriceTest.BasicTotal"));
    }

    @Test
    void apiMethodNamedLikeStdFunctionIsCaughtWithFixDirection() {
        var bad = LanguageRuleService.apiNameProblems(java.util.List.of("기존: Cart.addItem(String name, long price)", "추가: Cart.remove(String name): boolean", "추가: Cart.find(String name): long"));
        org.assertj.core.api.Assertions.assertThat(bad).hasSize(2);
        org.assertj.core.api.Assertions.assertThat(bad.getFirst()).contains("remove").contains("removeItem");
        org.assertj.core.api.Assertions.assertThat(LanguageRuleService.apiNameProblems(java.util.List.of("추가: Cart.removeItem(String name): boolean", "기존: Cart.countMatching(String p): long", "기존: Cart.findByName(String n): long"))).isEmpty();
        org.assertj.core.api.Assertions.assertThat(LanguageRuleService.apiNameProblems(null)).isEmpty();
    }

    @Test
    void threeLanguageLinesAreAlwaysAddedForDevPrompts() {
        assertTrue(LanguageRuleService.blueprintLine().contains("round()"));
        assertTrue(LanguageRuleService.codeLine().contains("Python"));
        assertTrue(LanguageRuleService.codeLine().contains("정수 일수") && LanguageRuleService.codeLine().contains("std::chrono"), "날짜는 정수 일수로, chrono 달력 연산 금지");
        assertFalse(LanguageRuleService.RULES_TABLE.contains("year_month_day"), "C++ 날짜 칸에 chrono 달력 타입을 권하지 않는다");
        assertTrue(LanguageRuleService.writingLine().contains(".java"));
    }
}
