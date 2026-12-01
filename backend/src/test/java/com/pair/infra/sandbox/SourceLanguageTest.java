package com.pair.infra.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

class SourceLanguageTest {

    @Test
    void of_picksLanguageByExtension_defaultsToJava() {
        assertEquals(SourceLanguage.JAVA, SourceLanguage.of(List.of("src/shop/A.java", "NOTES.md")));
        assertEquals(SourceLanguage.PYTHON, SourceLanguage.of(List.of("NOTES.md", "src/shop/a.py")));
        assertEquals(SourceLanguage.CPP, SourceLanguage.of(List.of("src/shop/a.h")));
        assertEquals(SourceLanguage.JAVA, SourceLanguage.of(List.of("NOTES.md")));
    }

    @Test
    void countTests_countsDeclarationsPerLanguage() {
        assertEquals(2, SourceLanguage.JAVA.countTests("@Test void a() {} @Test void b() {}"));
        assertEquals(2, SourceLanguage.PYTHON.countTests("def test_a():\n    pass\n\n    async def test_b(self):\n        pass\n# def test_c\ndef helper():\n    pass\n"));
        assertEquals(2, SourceLanguage.CPP.countTests("TEST(A, a) {}\n  TEST_F(B, b) {}\n// TEST(C, c)\n"));
    }
}
