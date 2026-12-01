package com.pair.domain.taskgen.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.LanguageVariantDto;
import com.pair.domain.taskgen.dto.TranslationDto;
import com.pair.domain.taskgen.service.LanguageVariantFixtures.FakeRunner;
import com.pair.domain.taskgen.service.LanguageVariantFixtures.FakeTranslator;
import com.pair.global.config.TaskGenTranslateProperties;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 번역 → 언어별 실행 검사 → 동일성 검사 → 재번역 → 제외 저장 흐름(가짜 실행기·가짜 모델) */
class LanguageVariantServiceTest {

    private final FakeRunner runner = new FakeRunner();
    private final List<String> steps = new ArrayList<>();

    private LanguageVariantService service(FakeTranslator ai, boolean multiLanguage, int retries, Boolean defaultEnabled) {
        TaskGenTranslateProperties cfg = new TaskGenTranslateProperties("test-model", "low", 2000, retries, defaultEnabled);
        TaskGenRunService run = multiLanguage ? new TaskGenRunService(runner, runner, 2) : new TaskGenRunService(runner, 2);
        return new LanguageVariantService(new TranslationService(ai, cfg), run, cfg);
    }

    private static LanguageVariantDto of(LanguageVariantService.Outcome o, String language) {
        return o.variants().stream().filter(v -> v.language().equals(language)).findFirst().orElseThrow();
    }

    @Test
    void translatesBothLanguagesAndKeepsTextUnchanged() {
        FakeTranslator ai = new FakeTranslator().reply("Python", LanguageVariantFixtures.python()).reply("C++", LanguageVariantFixtures.cpp());
        var o = service(ai, true, 2, false).generate(LanguageVariantFixtures.form(), LanguageVariantFixtures.java(), steps::add);

        assertNull(o.skipped());
        assertEquals(2, o.variants().size());
        for (String lang : List.of("PYTHON", "CPP")) {
            LanguageVariantDto v = of(o, lang);
            assertTrue(v.passed(), lang + " " + v.problems());
            assertEquals(1, v.attempts());
            assertEquals(LanguageVariantFixtures.java().description(), v.draft().description()); // 설명은 번역하지 않음
            assertEquals(LanguageVariantFixtures.java().answer(), v.draft().answer());
            assertTrue(v.draft().files().stream().anyMatch(f -> f.path().equals("NOTES.md")), "NOTES.md 는 그대로 따라온다");
        }
        assertEquals("test_points_per_item", of(o, "PYTHON").draft().hiddenFlaws().getFirst().caughtBy());
        assertEquals("PointsPerItem", of(o, "CPP").draft().hiddenFlaws().getFirst().caughtBy());
        assertEquals(2, o.usage().size());
        assertTrue(steps.stream().anyMatch(s -> s.startsWith(LanguageVariantService.STEP_TRANSLATING + ": Python")));
    }

    @Test
    void failingLanguageIsRetranslatedAloneWithFeedback() {
        TranslationDto missingTest = new TranslationDto(LanguageVariantFixtures.python().files(),
                List.of(new FileDraft("test/shop/test_hidden_price.py", LanguageVariantFixtures.PY_HIDDEN.replace("def test_bulk_discount", "def helper_only"))),
                LanguageVariantFixtures.python().solution(), LanguageVariantFixtures.python().altSolutions(), LanguageVariantFixtures.python().wrongFixes());
        FakeTranslator ai = new FakeTranslator().reply("Python", missingTest, LanguageVariantFixtures.python()).reply("C++", LanguageVariantFixtures.cpp());

        var o = service(ai, true, 2, false).generate(LanguageVariantFixtures.form(), LanguageVariantFixtures.java(), steps::add);

        assertTrue(of(o, "PYTHON").passed());
        assertEquals(2, of(o, "PYTHON").attempts());
        assertEquals(1, of(o, "CPP").attempts());
        assertEquals(2, LanguageVariantFixtures.calls(ai, "Python"));
        assertEquals(1, LanguageVariantFixtures.calls(ai, "C++")); // 통과한 언어는 다시 번역하지 않는다
        String retryInput = ai.inputs.stream().filter(i -> i.contains("Python 로 옮겨")).skip(1).findFirst().orElseThrow();
        assertTrue(retryInput.contains(EquivalenceCheckService.NAMES), "다시 번역할 때 실패한 검사 이름을 알려 준다");
    }

    @Test
    void languageFailingMoreThanRetriesIsDroppedButOthersStay() {
        TranslationDto wrongInput = new TranslationDto(LanguageVariantFixtures.cpp().files(),
                List.of(new FileDraft("test/shop/hidden_price_test.cpp", LanguageVariantFixtures.CPP_HIDDEN.replace("total(100, 20), 120", "total(100, 20), 121"))),
                LanguageVariantFixtures.cpp().solution(), LanguageVariantFixtures.cpp().altSolutions(), LanguageVariantFixtures.cpp().wrongFixes());
        FakeTranslator ai = new FakeTranslator().reply("Python", LanguageVariantFixtures.python()).reply("C++", wrongInput);

        var o = service(ai, true, 2, false).generate(LanguageVariantFixtures.form(), LanguageVariantFixtures.java(), steps::add);

        assertTrue(of(o, "PYTHON").passed());
        LanguageVariantDto cpp = of(o, "CPP");
        assertFalse(cpp.passed());
        assertEquals(3, cpp.attempts()); // 첫 번역 + 다시 번역 2번
        assertEquals(3, LanguageVariantFixtures.calls(ai, "C++"));
        assertTrue(cpp.problems().stream().anyMatch(p -> p.startsWith(EquivalenceCheckService.INPUTS)), cpp.problems().toString());
        assertEquals(3, cpp.log().size());
        assertEquals("dropped", cpp.summary().get("status"));
    }

    @Test
    void localRunModeSkipsTranslation() {
        FakeTranslator ai = new FakeTranslator().reply("Python", LanguageVariantFixtures.python()).reply("C++", LanguageVariantFixtures.cpp());
        var svc = service(ai, false, 2, false);

        var o = svc.generate(LanguageVariantFixtures.form(), LanguageVariantFixtures.java(), steps::add);

        assertNotNull(o.skipped());
        assertTrue(o.skipped().contains("local"));
        assertTrue(o.variants().isEmpty());
        assertTrue(ai.inputs.isEmpty(), "번역 호출을 하지 않는다");
        assertTrue(runner.runs.isEmpty(), "Java 원본도 다시 돌리지 않는다");
    }

    @Test
    void enabledFollowsFormThenSetting() {
        FakeTranslator ai = new FakeTranslator();
        assertFalse(service(ai, true, 2, false).enabled(new com.pair.domain.taskgen.dto.TaskGenRequest("DEV", "a", "b", "SELF", 20)));
        assertTrue(service(ai, true, 2, true).enabled(new com.pair.domain.taskgen.dto.TaskGenRequest("DEV", "a", "b", "SELF", 20)));
        assertFalse(service(ai, true, 2, true).enabled(LanguageVariantFixtures.form().withThreeLanguages(false)));
    }

    @Test
    void generatorExceptionInOneAttemptDoesNotStopOtherLanguages() {
        FakeTranslator ai = new FakeTranslator() {
            @Override
            public <T> Output<T> generate(String model, String system, String user, Class<T> type) {
                if (user.contains("Python 로 옮겨")) throw new IllegalStateException("모델 호출 실패");
                return super.generate(model, system, user, type);
            }
        }.reply("C++", LanguageVariantFixtures.cpp());

        var o = service(ai, true, 1, false).generate(LanguageVariantFixtures.form(), LanguageVariantFixtures.java(), steps::add);

        assertFalse(of(o, "PYTHON").passed());
        assertEquals(2, of(o, "PYTHON").attempts());
        assertTrue(of(o, "PYTHON").problems().getFirst().contains("모델 호출 실패"));
        assertTrue(of(o, "CPP").passed());
    }
}
