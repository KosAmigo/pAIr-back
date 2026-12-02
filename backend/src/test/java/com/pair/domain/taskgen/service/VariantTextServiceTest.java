package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.infra.sandbox.SourceLanguage;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 언어판 요구사항·설명이 Java 이름(splitPayable, long, List&lt;Long&gt;) 대신 그 언어 코드의 이름을 보이는지 */
class VariantTextServiceTest {

    private static final List<String> MEAL_REQ = List.of(
            "만들 기능: `MealCheckout.splitPayable(long mealAmount, long drinkAmount, int people): List<Long>` — 공동 주문의 인원별 부담액 목록을 반환합니다.",
            "- mealAmount: 식권 금액",
            "- drinkAmount: 음료 금액",
            "- people: 공동 주문 인원수",
            "예시: {\"method\":\"MealCheckout.splitPayable\",\"args\":[[\"mealAmount\",\"10000\"],[\"drinkAmount\",\"0\"],[\"people\",\"2\"]],\"expected\":\"[5000, 5000]\"}",
            "만들 기능: `MealCheckout.isFree(long mealAmount): boolean` — 무료 여부를 반환합니다.",
            "- mealAmount: 식권 금액",
            "예시: {\"method\":\"MealCheckout.isFree\",\"args\":[[\"mealAmount\",\"0\"]],\"expected\":\"true\"}");
    private static final List<String> MEAL_DESC = List.of(
            "행사운영팀은 인원별 부담액 기능을 요청했다.",
            "MealCheckout.splitPayable과 isFree를 구현하세요.");

    private static final String PY = """
            from event.discount_policy import DiscountPolicy


            class MealCheckout:
                def __init__(self):
                    self._policy = DiscountPolicy()

                def payable(self, meal_amount: int, drink_amount: int) -> int:
                    return meal_amount + drink_amount

                def split_payable(self, meal_amount: int, drink_amount: int, people: int) -> list[int]:
                    raise NotImplementedError("TODO")

                def is_free(self, meal_amount):
                    raise NotImplementedError("TODO")
            """;

    private static DevDraftDto draft(List<String> desc, List<String> req, List<FileDraft> files) {
        return new DevDraftDto("t", "s", "c", "기능 구현", desc, req, "a", files, List.of(), List.of(), "보통", List.of(), List.of(),
                List.of(), "f", List.of(), List.of(), List.of());
    }

    @Test
    void pythonVariantShowsPythonSignatureNamesAndBooleans() {
        DevDraftDto out = VariantTextService.localize(draft(MEAL_DESC, MEAL_REQ, List.of(new FileDraft("src/event/meal_checkout.py", PY))), SourceLanguage.PYTHON);
        List<String> r = out.requirements();
        assertThat(r.get(0)).isEqualTo("만들 기능: `MealCheckout.split_payable(meal_amount: int, drink_amount: int, people: int) -> list[int]` — 공동 주문의 인원별 부담액 목록을 반환합니다.");
        assertThat(r.subList(1, 4)).containsExactly("- meal_amount: 식권 금액", "- drink_amount: 음료 금액", "- people: 공동 주문 인원수");
        assertThat(r.get(4)).contains("\"method\":\"MealCheckout.split_payable\"").contains("[\"meal_amount\",\"10000\"]").contains("[\"drink_amount\",\"0\"]");
        assertThat(r.get(5)).startsWith("만들 기능: `MealCheckout.is_free(meal_amount)` —");
        assertThat(r.get(7)).contains("\"method\":\"MealCheckout.is_free\"").contains("\"expected\":\"True\"");
        assertThat(out.description().get(1)).isEqualTo("MealCheckout.split_payable과 is_free를 구현하세요.");
        assertThat(String.join("\n", r)).doesNotContain("List<Long>").doesNotContain("splitPayable").doesNotContain("mealAmount");
    }

    @Test
    void cppVariantShowsHeaderDeclaration() {
        String header = """
                #pragma once
                #include <map>
                #include <string>
                #include "print/day.h"

                namespace print {

                class PrintIntake {
                public:
                    void register_(const std::string& name, const std::string& kind, const DateTime& received_at);
                    int count_on(const Day& day) const;
                    std::map<Day, int> counts_between(const Day& from, const Day& to) const;

                private:
                    std::vector<IntakeRow> registrations_;
                };

                }  // namespace print
                """;
        List<String> req = List.of(
                "만들 기능: `PrintIntake.countsBetween(LocalDate from, LocalDate to): Map<LocalDate, Integer>` — 조회 기간의 업무일별 접수 건수를 반환합니다.",
                "- from: 조회 시작일",
                "- to: 조회 종료일",
                "예시 준비: {\"method\":\"PrintIntake.countsBetween\",\"text\":\"접수한 작업: 해솔, 본문, 2026-06-12 10:00\"}",
                "예시: {\"method\":\"PrintIntake.countsBetween\",\"args\":[[\"from\",\"2026-06-12\"],[\"to\",\"2026-06-13\"]],\"expected\":\"2026-06-12:1, 2026-06-13:0\"}");
        List<String> desc = List.of("기간별 건수를 조회하는 countsBetween을 구현하세요.");
        DevDraftDto out = VariantTextService.localize(draft(desc, req, List.of(new FileDraft("src/print/print_intake.h", header),
                new FileDraft("src/print/print_intake.cpp", "#include \"print/print_intake.h\"\n"))), SourceLanguage.CPP);
        assertThat(out.requirements().getFirst()).isEqualTo(
                "만들 기능: `std::map<Day, int> PrintIntake::counts_between(const Day& from, const Day& to)` — 조회 기간의 업무일별 접수 건수를 반환합니다.");
        assertThat(out.requirements().get(1)).isEqualTo("- from: 조회 시작일");
        assertThat(out.requirements().get(3)).contains("\"method\":\"PrintIntake.counts_between\"");
        assertThat(out.requirements().get(4)).contains("\"method\":\"PrintIntake.counts_between\"").contains("\"expected\":\"2026-06-12:1, 2026-06-13:0\"");
        assertThat(out.description().getFirst()).isEqualTo("기간별 건수를 조회하는 counts_between을 구현하세요.");
    }

    @Test
    void renamedPythonParameterFollowsPosition() {
        String py = "class PrintIntake:\n    def counts_between(self, from_day, to_day):\n        raise NotImplementedError(\"TODO\")\n";
        List<String> req = List.of(
                "만들 기능: `PrintIntake.countsBetween(LocalDate from, LocalDate to): Map<LocalDate, Integer>` — 건수를 반환합니다.",
                "- from: 조회 시작일",
                "- to: 조회 종료일",
                "예시: {\"method\":\"PrintIntake.countsBetween\",\"args\":[[\"from\",\"2026-06-12\"],[\"to\",\"2026-06-13\"]],\"expected\":\"1\"}");
        DevDraftDto out = VariantTextService.localize(draft(List.of(), req, List.of(new FileDraft("src/print/print_intake.py", py))), SourceLanguage.PYTHON);
        assertThat(out.requirements().get(0)).contains("`PrintIntake.counts_between(from_day, to_day)`");
        assertThat(out.requirements().subList(1, 3)).containsExactly("- from_day: 조회 시작일", "- to_day: 조회 종료일");
        assertThat(out.requirements().get(3)).contains("[\"from_day\",\"2026-06-12\"]").contains("[\"to_day\",\"2026-06-13\"]");
    }

    @Test
    void unknownDeclarationOrJavaKeepsText() {
        DevDraftDto java = draft(MEAL_DESC, MEAL_REQ, List.of(new FileDraft("src/event/MealCheckout.java", "class MealCheckout {}")));
        assertThat(VariantTextService.localize(java, SourceLanguage.JAVA)).isSameAs(java);
        DevDraftDto noMatch = draft(MEAL_DESC, MEAL_REQ, List.of(new FileDraft("src/event/other.py", "class Other:\n    def run(self):\n        pass\n")));
        assertThat(VariantTextService.localize(noMatch, SourceLanguage.PYTHON).requirements()).isEqualTo(MEAL_REQ);
    }

    @Test
    void assembleLocalizesTranslatedVariant() {
        DevDraftDto java = LanguageVariantFixtures.java();
        DevDraftDto py = TranslationService.assemble(java, LanguageVariantFixtures.python());
        assertThat(py.title()).isEqualTo(java.title());
        assertThat(py.files()).isNotEmpty();
    }
}
