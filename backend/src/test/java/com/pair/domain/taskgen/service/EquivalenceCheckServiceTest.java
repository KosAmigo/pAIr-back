package com.pair.domain.taskgen.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.TranslationDto;
import com.pair.domain.taskgen.service.LanguageVariantFixtures.FakeRunner;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EquivalenceCheckServiceTest {

    private static final DevDraftDto JAVA = LanguageVariantFixtures.java();

    private static EquivalenceCheckService.Runs runs(DevDraftDto d) {
        var r = new DevRunService(new FakeRunner(), d);
        return new EquivalenceCheckService.Runs(r.startHidden(), r.solved(), r.wrongRuns().stream().map(DevRunService.WrongRun::result).toList());
    }

    private static List<GenCheckResultDto> check(DevDraftDto target) {
        return EquivalenceCheckService.check(JAVA, runs(JAVA), target, runs(target));
    }

    private static GenCheckResultDto named(List<GenCheckResultDto> all, String name) {
        return all.stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void faithfulTranslationsPassEveryCheck() {
        for (TranslationDto t : List.of(LanguageVariantFixtures.python(), LanguageVariantFixtures.cpp())) {
            List<GenCheckResultDto> out = check(TranslationService.assemble(JAVA, t));
            assertEquals(7, out.size());
            out.forEach(c -> assertTrue(c.ok(), c.name() + ": " + c.detail()));
        }
    }

    @Test
    void differentTestInputIsCaught() {
        TranslationDto py = LanguageVariantFixtures.python();
        DevDraftDto changed = TranslationService.assemble(JAVA, new TranslationDto(py.files(),
                List.of(new DevDraftDto.FileDraft("test/shop/test_hidden_price.py", LanguageVariantFixtures.PY_HIDDEN.replace("== 7", "== 8"))),
                py.solution(), py.altSolutions(), py.wrongFixes()));
        GenCheckResultDto inputs = named(check(changed), EquivalenceCheckService.INPUTS);
        assertFalse(inputs.ok());
        assertTrue(inputs.detail().contains("bulkdiscount"), inputs.detail());
    }

    @Test
    void renamedOrMissingTestIsCaught() {
        TranslationDto py = LanguageVariantFixtures.python();
        DevDraftDto renamed = TranslationService.assemble(JAVA, new TranslationDto(py.files(),
                List.of(new DevDraftDto.FileDraft("test/shop/test_hidden_price.py", LanguageVariantFixtures.PY_HIDDEN.replace("test_bulk_discount", "test_volume_discount"))),
                py.solution(), py.altSolutions(), py.wrongFixes()));
        GenCheckResultDto names = named(check(renamed), EquivalenceCheckService.NAMES);
        assertFalse(names.ok());
        assertTrue(names.detail().contains("bulkDiscount") && names.detail().contains("test_volume_discount"), names.detail());
    }

    @Test
    void differentFailureSetsAreCaught() {
        TranslationDto py = LanguageVariantFixtures.python();
        // 시작 코드가 숨은 테스트를 잡지 못하면(표식 없음) 시작 코드 실패 집합이 달라진다
        DevDraftDto weakStart = TranslationService.assemble(JAVA, new TranslationDto(
                List.of(new DevDraftDto.FileDraft("src/shop/price.py", LanguageVariantFixtures.pySrc("# ok")), py.files().get(1)),
                py.hiddenTests(), py.solution(), py.altSolutions(), py.wrongFixes()));
        assertFalse(named(check(weakStart), EquivalenceCheckService.START_FAILS).ok());
        // 오답 하나가 다른 테스트에서 실패하면 오답 실패 집합이 달라진다
        DevDraftDto otherWrong = TranslationService.assemble(JAVA, new TranslationDto(py.files(), py.hiddenTests(), py.solution(), py.altSolutions(),
                List.of(py.wrongFixes().getFirst(), new DevDraftDto.WrongFix("y",
                        List.of(new DevDraftDto.FileDraft("src/shop/price.py", LanguageVariantFixtures.pySrc("# FAILS=pointsperitem")))))));
        assertFalse(named(check(otherWrong), EquivalenceCheckService.WRONG_FAILS).ok());
    }

    @Test
    void solutionThatFailsATestIsCaught() {
        TranslationDto py = LanguageVariantFixtures.python();
        DevDraftDto badSolution = TranslationService.assemble(JAVA, new TranslationDto(py.files(), py.hiddenTests(),
                List.of(new DevDraftDto.FileDraft("src/shop/price.py", LanguageVariantFixtures.pySrc("# FAILS=bulkdiscount"))), py.altSolutions(), py.wrongFixes()));
        assertFalse(named(check(badSolution), EquivalenceCheckService.SOLVED).ok());
    }

    @Test
    void apiShapeNeedsSameNamesAndParameterCounts() {
        TranslationDto py = LanguageVariantFixtures.python();
        DevDraftDto oneParam = TranslationService.assemble(JAVA, new TranslationDto(
                List.of(new DevDraftDto.FileDraft("src/shop/price.py", "def total(a):\n    return a\n"), py.files().get(1)),
                py.hiddenTests(), py.solution(), py.altSolutions(), py.wrongFixes()));
        GenCheckResultDto api = named(check(oneParam), EquivalenceCheckService.API);
        assertFalse(api.ok());
        assertTrue(api.detail().contains("total/2"), api.detail());
        // 이름 규칙 변환(camelCase → snake_case)은 허용
        Set<String> calls = EquivalenceCheckService.shape(TranslationService.assemble(JAVA,
                new TranslationDto(List.of(new DevDraftDto.FileDraft("src/shop/price.py", "def points_per_item(self, a, b):\n    return a\n")), List.of(), List.of(), List.of(), List.of()))).callables();
        assertEquals(Set.of("pointsperitem/2"), calls);
    }

    @Test
    void descriptionMustNotNameJavaFilesOrMissingClasses() {
        DevDraftDto base = TranslationService.assemble(JAVA, LanguageVariantFixtures.python());
        DevDraftDto withExtension = new DevDraftDto(base.title(), base.summary(), base.code(), base.category(), List.of("Price.java 를 고친다."), base.requirements(),
                base.answer(), base.files(), base.hiddenTests(), base.solution(), base.difficulty(), base.competencies(), base.trapKeywords(), base.wrongFixes(),
                base.taskFollowUp(), base.altSolutions(), base.judgmentPoints(), base.hiddenFlaws());
        GenCheckResultDto m = named(check(withExtension), EquivalenceCheckService.MENTIONS);
        assertFalse(m.ok());
        assertTrue(m.detail().contains(".java"));
    }

    @Test
    void literalsIgnoreCommentsAndDigitSeparators() {
        assertEquals(Set.of("n:1000000", "s:ok"), EquivalenceCheckService.literals(SourceLanguage.JAVA, "assertEquals(1_000_000L, f(\"ok\")); // 5 \"no\""));
        assertEquals(Set.of("n:1000000", "s:ok"), EquivalenceCheckService.literals(SourceLanguage.PYTHON, "assert f('ok') == 1_000_000  # 5 'no'"));
        assertEquals(Set.of("n:1000000", "s:ok"), EquivalenceCheckService.literals(SourceLanguage.CPP, "EXPECT_EQ(f(\"ok\"), 1'000'000LL);"));
        assertEquals(3, EquivalenceCheckService.arity("Map<String, Integer> m, int a, List<Long> l"));
    }
}
