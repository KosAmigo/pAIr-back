package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto.FileDraft;
import com.pair.domain.taskgen.dto.LanguageVariantDto;
import com.pair.domain.taskgen.dto.OutputTranslationDto;
import com.pair.domain.taskgen.service.OutputTaskFixtures.FakeRunner;
import com.pair.global.config.TaskGenTranslateProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 출력 비교형 세 언어 번역: 클래스만 번역, Main 은 명령 목록으로, 사례는 공통, M8 은 같은 입력 → 같은 출력(가짜 모델·가짜 실행기) */
class OutputLanguageVariantTest {

    private final FakeRunner runner = new FakeRunner();

    /** 출력 비교형 번역 답을 언어별로 차례로 주는 가짜 모델. 받은 시스템 글·입력을 남긴다 */
    static final class FakeOutputTranslator implements TaskGenAiService {
        final Map<String, List<OutputTranslationDto>> answers = new LinkedHashMap<>();
        final List<String> systems = new ArrayList<>(), inputs = new ArrayList<>();

        FakeOutputTranslator reply(String language, OutputTranslationDto... dto) {
            answers.put(language, new ArrayList<>(List.of(dto)));
            return this;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Output<T> generate(String model, String system, String user, Class<T> type) {
            systems.add(system);
            inputs.add(user);
            List<OutputTranslationDto> list = answers.get(user.contains("Python 로 옮겨") ? "Python" : "C++");
            return new Output<>((T) (list.size() > 1 ? list.removeFirst() : list.getFirst()), 10, 20);
        }
    }

    private LanguageVariantService service(FakeOutputTranslator ai) {
        TaskGenTranslateProperties cfg = new TaskGenTranslateProperties("test-model", "low", 2000, 2, false);
        return new LanguageVariantService(new TranslationService(ai, cfg), new TaskGenRunService(runner, runner, 2), cfg);
    }

    private static LanguageVariantDto of(LanguageVariantService.Outcome o, String language) {
        return o.variants().stream().filter(v -> v.language().equals(language)).findFirst().orElseThrow();
    }

    private static List<String> paths(List<FileDraft> files) {
        return files.stream().map(FileDraft::path).toList();
    }

    @Test
    @DisplayName("Python, C++ 모두 첫 번역에 통과: 클래스 번역 + 그 언어 Main(읽기 전용) + Java 와 같은 사례, 출력 비교형으로 저장할 모양")
    void translatesBothLanguages() {
        DevDraftDto java = OutputCheckServiceTest.draft(runner);
        FakeOutputTranslator ai = new FakeOutputTranslator().reply("Python", OutputVariantFixtures.python()).reply("C++", OutputVariantFixtures.cpp());

        var o = service(ai).generate(OutputTaskFixtures.FORM, java, s -> {});

        LanguageVariantDto py = of(o, "PYTHON"), cpp = of(o, "CPP");
        assertThat(py.passed()).as("%s", py.problems()).isTrue();
        assertThat(cpp.passed()).as("%s", cpp.problems()).isTrue();
        assertThat(py.attempts()).isEqualTo(1);
        DevDraftDto p = py.draft();
        assertThat(p.outputTask()).isTrue();
        assertThat(paths(p.files())).contains("src/order/order_checkout.py", "src/main.py", "issues/ISSUE-142.md", "docs/meeting-0612.md", "docs/reward-policy-2025.md", "cases/sample_1.in", "cases/sample_1.out", "cases/my_1.in")
                .doesNotContain("src/Main.java");
        assertThat(p.files().stream().filter(f -> f.path().equals("src/main.py")).findFirst().orElseThrow().content())
                .isEqualTo(new OutputMainService().pythonMain(p.commandList())).contains("from order.order_checkout import OrderCheckout", "obj.add_item(");
        assertThat(paths(cpp.draft().files())).contains("src/main.cpp", "src/order/order_checkout.h");
        assertThat(cpp.draft().files().stream().filter(f -> f.path().equals("src/main.cpp")).findFirst().orElseThrow().content()).contains("#include \"order/order_checkout.h\"");
        assertThat(p.hiddenTests()).isEqualTo(java.hiddenTests());
        assertThat(p.cases()).isEqualTo(java.cases());
        assertThat(p.hiddenFlaws()).isEqualTo(java.hiddenFlaws());
        assertThat(String.join("\n", p.requirements())).contains("`add_item(name, price, quantity)`").doesNotContain("`addItem(");
        assertThat(String.join("\n", cpp.draft().requirements())).contains("`addItem(name, price, quantity)`");
        // 번역 프롬프트와 입력에 테스트형 문구가 없고 Main 이 부르는 모양이 있다
        assertThat(ai.systems).allSatisfy(s -> assertThat(s).doesNotContain("숨은 테스트", "공개 테스트", "test/<pkg>"));
        assertThat(ai.inputs.getFirst()).contains("[Main 이 부르는 모양]", "add_item(str, int, int)", "src/order/order_checkout.py").doesNotContain("src/Main.java");
        assertThat(ai.inputs.get(1)).contains("addItem(std::string, long long, long long)", "src/order/order_checkout.h");
    }

    @Test
    @DisplayName("번역 비용도 과제 비용 상한 안: 다음 번역 어림이 남은 예산을 넘으면 번역하지 않고 그 언어를 실패로 둔다(세 언어 필수라 건너뛰지 않음)")
    void translationStopsAtCostCap() {
        DevDraftDto java = OutputCheckServiceTest.draft(runner);
        FakeOutputTranslator ai = new FakeOutputTranslator().reply("Python", OutputVariantFixtures.python()).reply("C++", OutputVariantFixtures.cpp());
        // 남은 예산 $0.20, 번역 1번 실제 $0.12: Python 첫 번역(어림 $0.15)은 하고, C++ 는 $0.12 + 어림 $0.12 > $0.20 이라 하지 않는다
        var budget = new LanguageVariantService.Budget(0.20, u -> 0.12);

        var o = service(ai).generate(OutputTaskFixtures.FORM, java, s -> {}, budget);

        assertThat(of(o, "PYTHON").passed()).isTrue();
        LanguageVariantDto cpp = of(o, "CPP");
        assertThat(cpp.passed()).isFalse();
        assertThat(cpp.attempts()).isZero();
        assertThat(cpp.problems()).singleElement().asString().startsWith(LanguageVariantService.CAP_PROBLEM).contains("$0.20");
        assertThat(ai.inputs).hasSize(1);
        assertThat(DevTaskGeneratorService.languageCheck(cpp).ok()).isFalse();
    }

    @Test
    @DisplayName("번역한 정답이 Java 와 다른 출력이면 사례별 Java·번역 출력을 알려 다시 번역하고, 고치면 통과")
    void retranslatesWithCaseDiff() {
        DevDraftDto java = OutputCheckServiceTest.draft(runner);
        FakeOutputTranslator ai = new FakeOutputTranslator().reply("Python", OutputVariantFixtures.python(OutputVariantFixtures.PY_POLICY), OutputVariantFixtures.python())
                .reply("C++", OutputVariantFixtures.cpp());

        LanguageVariantDto py = of(service(ai).generate(OutputTaskFixtures.FORM, java, s -> {}), "PYTHON");

        assertThat(py.passed()).isTrue();
        assertThat(py.attempts()).isEqualTo(2);
        String retry = ai.inputs.stream().filter(i -> i.contains("Python 로 옮겨")).toList().get(1);
        assertThat(retry).contains(EquivalenceCheckService.OUT_SOLVED, "required_1", "`ADD 가방 23456 1`", "1째 줄", "기대 출력 `230`", "번역 출력 `235`");
    }

    @Test
    @DisplayName("시작 코드의 불일치 사례가 Java 와 다르면(번역이 결함을 고쳐 버림) 실패하고 끝내 못 고치면 그 언어는 실패")
    void starterMustKeepTheFlaw() {
        DevDraftDto java = OutputCheckServiceTest.draft(runner);
        OutputTranslationDto good = OutputVariantFixtures.python();
        OutputTranslationDto flawFixed = new OutputTranslationDto(List.of(good.files().get(0), new FileDraft("src/order/reward_policy.py", OutputVariantFixtures.PY_POLICY_FIXED)),
                good.solution());
        FakeOutputTranslator ai = new FakeOutputTranslator().reply("Python", flawFixed).reply("C++", OutputVariantFixtures.cpp());

        LanguageVariantDto py = of(service(ai).generate(OutputTaskFixtures.FORM, java, s -> {}), "PYTHON");

        assertThat(py.passed()).isFalse();
        assertThat(String.join(" ", py.problems())).contains(EquivalenceCheckService.OUT_START, "required_1", "1째 줄: Java 시작 코드 출력 `235`");
        assertThat(py.log().getLast()).containsKey("stoppedEarly");
    }

    @Test
    @DisplayName("번역 프롬프트와 입력에 다른 풀이·오답이 없고, 번역본 초안의 다른 풀이·오답은 비어 있다")
    void translatesOnlyStarterAndSolution() {
        DevDraftDto java = OutputCheckServiceTest.draft(runner);
        FakeOutputTranslator ai = new FakeOutputTranslator().reply("Python", OutputVariantFixtures.python()).reply("C++", OutputVariantFixtures.cpp());

        var o = service(ai).generate(OutputTaskFixtures.FORM, java, s -> {});

        assertThat(ai.systems).allSatisfy(s -> assertThat(s).doesNotContain("altSolutions", "wrongFixes"));
        assertThat(ai.inputs).allSatisfy(i -> assertThat(i).doesNotContain("altSolutions", "wrongFixes"));
        assertThat(of(o, "PYTHON").draft().altSolutions()).isEmpty();
        assertThat(of(o, "PYTHON").draft().wrongFixes()).isEmpty();
    }

    @Test
    @DisplayName("줄 비교: 같으면 null, 다르면 몇째 줄이 다른지(줄 끝 공백·끝 빈 줄은 무시)")
    void lineDiffNamesTheLine() {
        assertThat(EquivalenceCheckService.lineDiff("a\nb \n", "a\nb", "기대 출력")).isNull();
        assertThat(EquivalenceCheckService.lineDiff("a\nb", "a\nc", "기대 출력")).isEqualTo("2째 줄: 기대 출력 `b`, 번역 출력 `c`");
        assertThat(EquivalenceCheckService.lineDiff("a\nb", "a", "기대 출력")).contains("2째 줄", "(줄 없음)");
    }
}
