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

    @Test
    void nameClashCompileErrorGetsStdHintInRetryFeedback() {
        var failed = List.of(new com.pair.domain.taskgen.dto.GenCheckResultDto("컴파일", false,
                "컴파일되지 않습니다 (src/commute/ReceiptArchiveIndex.cpp:127 no matching function for call to 'ReceiptArchiveIndex::remove(std::vector<std::string>::iterator, std::vector<std::string>::iterator, const std::string&)')"));
        var style = new com.pair.domain.taskgen.dto.GenCheckResultDto(LanguageStyleService.CHECK, true, "ok");
        String fb = LanguageVariantService.feedback(failed, style);
        assertTrue(fb.contains("std::remove"), fb);
        var plain = List.of(new com.pair.domain.taskgen.dto.GenCheckResultDto("컴파일", false, "x.cpp:3 no matching function for call to 'Foo::bar(int)'"));
        assertFalse(LanguageVariantService.feedback(plain, style).contains("이름 충돌"));
        assertTrue(LanguageVariantService.nameClashHint("call of overloaded 'find(int&)' is ambiguous").isPresent());
    }

    @Test
    void translationRulesCarryNameRules() {
        assertTrue(TranslationService.CPP_NAME_RULES.contains("std::remove"));
        assertTrue(TranslationService.CPP_NAME_RULES.contains("templateValue_"));
    }

    private final FakeRunner runner = new FakeRunner();
    private final List<String> steps = new ArrayList<>();

    private LanguageVariantService service(FakeTranslator ai, boolean multiLanguage, int retries, boolean requireDocker) {
        TaskGenTranslateProperties cfg = new TaskGenTranslateProperties("test-model", "low", 2000, retries, requireDocker);
        TaskGenRunService run = multiLanguage ? new TaskGenRunService(runner, runner, 2) : new TaskGenRunService(runner, 2);
        return new LanguageVariantService(new TranslationService(ai, cfg), run, cfg);
    }

    private static LanguageVariantDto of(LanguageVariantService.Outcome o, String language) {
        return o.variants().stream().filter(v -> v.language().equals(language)).findFirst().orElseThrow();
    }

    @Test
    void translatesBothLanguagesAndKeepsTextUnchanged() {
        FakeTranslator ai = new FakeTranslator().reply("Python", LanguageVariantFixtures.python()).reply("C++", LanguageVariantFixtures.cpp());
        var o = service(ai, true, 2, false).generate(LanguageVariantFixtures.form(), LanguageVariantFixtures.java(), s -> steps.add(s.text()));

        assertNull(o.skipped());
        assertEquals(2, o.variants().size());
        for (String lang : List.of("PYTHON", "CPP")) {
            LanguageVariantDto v = of(o, lang);
            assertTrue(v.passed(), lang + " " + v.problems());
            assertEquals(1, v.attempts());
            assertEquals(LanguageVariantFixtures.java().description(), v.draft().description());
            assertEquals(LanguageVariantFixtures.java().answer(), v.draft().answer());
            assertTrue(v.draft().files().stream().anyMatch(f -> f.path().equals("NOTES.md")), "NOTES.md 는 그대로 따라온다");
        }
        assertEquals("test_points_per_item", of(o, "PYTHON").draft().hiddenFlaws().getFirst().caughtBy());
        assertEquals("PointsPerItem", of(o, "CPP").draft().hiddenFlaws().getFirst().caughtBy());
        assertEquals(2, o.usage().size());
        assertTrue(steps.stream().anyMatch(s -> s.startsWith(LanguageVariantService.STEP_TRANSLATING + ": Python")));
    }

    @Test
    void translationStepsCarryKeyAndDetail() {
        FakeTranslator ai = new FakeTranslator().reply("Python", LanguageVariantFixtures.python()).reply("C++", LanguageVariantFixtures.cpp());
        List<com.pair.domain.taskgen.dto.GenStepDto> got = new ArrayList<>();
        service(ai, true, 2, false).generate(LanguageVariantFixtures.form(), LanguageVariantFixtures.java(), got::add);

        assertEquals(List.of("Python 1/3", "C++ 1/3"), got.stream().map(com.pair.domain.taskgen.dto.GenStepDto::detail).toList());
        assertTrue(got.stream().allMatch(g -> g.key() == com.pair.domain.taskgen.entity.GenStep.TRANSLATE));
    }

    @Test
    void failingLanguageIsRetranslatedAloneWithFeedback() {
        TranslationDto missingTest = new TranslationDto(LanguageVariantFixtures.python().files(),
                List.of(new FileDraft("test/shop/test_hidden_price.py", LanguageVariantFixtures.PY_HIDDEN.replace("def test_bulk_discount", "def helper_only"))),
                LanguageVariantFixtures.python().solution(), LanguageVariantFixtures.python().altSolutions(), LanguageVariantFixtures.python().wrongFixes());
        FakeTranslator ai = new FakeTranslator().reply("Python", missingTest, LanguageVariantFixtures.python()).reply("C++", LanguageVariantFixtures.cpp());

        var o = service(ai, true, 2, false).generate(LanguageVariantFixtures.form(), LanguageVariantFixtures.java(), s -> steps.add(s.text()));

        assertTrue(of(o, "PYTHON").passed());
        assertEquals(2, of(o, "PYTHON").attempts());
        assertEquals(1, of(o, "CPP").attempts());
        assertEquals(2, LanguageVariantFixtures.calls(ai, "Python"));
        assertEquals(1, LanguageVariantFixtures.calls(ai, "C++"));
        String retryInput = ai.inputs.stream().filter(i -> i.contains("Python 로 옮겨")).skip(1).findFirst().orElseThrow();
        assertTrue(retryInput.contains(EquivalenceCheckService.NAMES), "다시 번역할 때 실패한 검사 이름을 알려 준다");
    }

    @Test
    void languageFailingTheSameWayTwiceInARowStopsBeforeTheThirdTry() {
        TranslationDto wrongInput = new TranslationDto(LanguageVariantFixtures.cpp().files(),
                List.of(new FileDraft("test/shop/hidden_price_test.cpp", LanguageVariantFixtures.CPP_HIDDEN.replace("total(100, 20), 120", "total(100, 20), 121"))),
                LanguageVariantFixtures.cpp().solution(), LanguageVariantFixtures.cpp().altSolutions(), LanguageVariantFixtures.cpp().wrongFixes());
        FakeTranslator ai = new FakeTranslator().reply("Python", LanguageVariantFixtures.python()).reply("C++", wrongInput);

        var o = service(ai, true, 2, false).generate(LanguageVariantFixtures.form(), LanguageVariantFixtures.java(), s -> steps.add(s.text()));

        assertTrue(of(o, "PYTHON").passed());
        LanguageVariantDto cpp = of(o, "CPP");
        assertFalse(cpp.passed());
        assertEquals(2, cpp.attempts());
        assertEquals(2, LanguageVariantFixtures.calls(ai, "C++"));
        assertTrue(cpp.problems().stream().anyMatch(p -> p.startsWith(EquivalenceCheckService.INPUTS)), cpp.problems().toString());
        assertEquals(2, cpp.log().size());
        assertTrue(cpp.log().getLast().containsKey("stoppedEarly"));
        assertEquals("failed", cpp.summary().get("status"));
    }

    @Test
    void sameFailureSignatureNeedsSameCheckNameAndSameErrorStart() {
        var a = List.of(new com.pair.domain.taskgen.dto.GenCheckResultDto("컴파일", false, "error: no match for operator/"));
        var same = List.of(new com.pair.domain.taskgen.dto.GenCheckResultDto("컴파일", false, "error: no match for operator/"));
        var otherError = List.of(new com.pair.domain.taskgen.dto.GenCheckResultDto("컴파일", false, "error: 'sys_days' was not declared"));
        var otherCheck = List.of(new com.pair.domain.taskgen.dto.GenCheckResultDto("숨은 테스트", false, "error: no match for operator/"));
        assertEquals(LanguageVariantService.signature(a), LanguageVariantService.signature(same));
        assertFalse(LanguageVariantService.signature(a).equals(LanguageVariantService.signature(otherError)));
        assertFalse(LanguageVariantService.signature(a).equals(LanguageVariantService.signature(otherCheck)));
    }

    @Test
    void languageResultsShowUpAsChecksAndAFailedLanguageFailsTheJob() {
        var ok = DevTaskGeneratorService.languageCheck(new LanguageVariantDto("PYTHON", true, 2, null, List.of(), List.of()));
        var dropped = DevTaskGeneratorService.languageCheck(new LanguageVariantDto("CPP", false, 3, null, List.of("M8 테스트 이름이 같음: 빠졌습니다"), List.of()));

        assertEquals("세 언어 출제: Python", ok.name());
        assertTrue(ok.ok());
        assertEquals("세 언어 출제: C++", dropped.name());
        assertFalse(dropped.ok());
        assertTrue(dropped.needsRegeneration(), "한 언어라도 끝내 통과하지 못하면 이 생성은 실패다");
        assertTrue(dropped.detail().contains("생성을 실패로 처리"));
        assertTrue(dropped.detail().contains("M8 테스트 이름이 같음"));
    }

    @Test
    void localRunModeSkipsTranslation() {
        FakeTranslator ai = new FakeTranslator().reply("Python", LanguageVariantFixtures.python()).reply("C++", LanguageVariantFixtures.cpp());
        var svc = service(ai, false, 2, false);

        var o = svc.generate(LanguageVariantFixtures.form(), LanguageVariantFixtures.java(), s -> steps.add(s.text()));

        assertNotNull(o.skipped());
        assertTrue(o.skipped().contains("local"));
        assertTrue(o.variants().isEmpty());
        assertTrue(ai.inputs.isEmpty(), "번역 호출을 하지 않는다");
        assertTrue(runner.runs.isEmpty(), "Java 원본도 다시 돌리지 않는다");
    }

    @Test
    void devGenerationIsRefusedAtStartWhenTheRunModeIsLocal() {
        FakeTranslator ai = new FakeTranslator();
        var e = org.junit.jupiter.api.Assertions.assertThrows(com.pair.global.error.BadRequestException.class, () -> service(ai, false, 2, true).requireStartable());
        assertEquals("개발 과제는 세 언어 검사가 필요해 실행 방식이 docker 또는 remote여야 합니다.", e.getMessage());
        service(ai, true, 2, true).requireStartable();
        service(ai, false, 2, false).requireStartable(); // 테스트용 설정(require-docker=false)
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

        var o = service(ai, true, 1, false).generate(LanguageVariantFixtures.form(), LanguageVariantFixtures.java(), s -> steps.add(s.text()));

        assertFalse(of(o, "PYTHON").passed());
        assertEquals(2, of(o, "PYTHON").attempts());
        assertTrue(of(o, "PYTHON").problems().getFirst().contains("모델 호출 실패"));
        assertTrue(of(o, "CPP").passed());
    }
}
