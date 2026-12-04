package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.TaskGenFixtures.f;
import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.SoloAnswerDto;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.global.config.PairProperties;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.ai.AiUnavailableException;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.CodeRunner.TestCase;
import com.pair.infra.sandbox.LocalJvmRunner;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 가짜 AI + 가짜 CodeRunner 로 참고 지표 "AI 단독 풀이"의 기록 규칙을 확인한다 (실제 AI 호출·자바 컴파일 없음).
 * 실제 LocalJvmRunner 로 끝까지 도는 연결 확인은 realRunnerEndToEnd 1개만 한다.
 */
class SoloSolveServiceTest {

    private static final String TEST = "package calc;\nimport static org.junit.jupiter.api.Assertions.assertEquals;\nimport org.junit.jupiter.api.Test;\n";
    private static final String RIGHT = "package calc;\npublic class Calc { public static int abs(int n) { return n < 0 ? -n : n; } }\n";
    private static final String WRONG = "package calc;\npublic class Calc { public static int abs(int n) { return n; } }\n";
    private static final String UNFAIR = "package calc;\npublic class Calc { public static int abs(int n) { return n == 0 ? 1 : n; } }\n";
    private static final String BROKEN = "package calc;\npublic class Calc { public static int abs(int n) { return n < 0 ? -n : ; } }\n";

    /** 준비한 답(SoloAnswerDto)이나 오류를 차례로 돌려주는 가짜 AI. 요청 전체를 기록한다 */
    static class FakeAi implements TaskGenAiService {
        final Deque<Object> script = new ArrayDeque<>();
        final List<String> models = new ArrayList<>();
        final List<String> systems = new ArrayList<>();
        final List<String> users = new ArrayList<>();
        final List<String> efforts = new ArrayList<>();

        @Override
        public <T> Output<T> generate(String model, String system, String user, Class<T> type) {
            return generate(model, system, user, type, 0, "");
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Output<T> generate(String model, String system, String user, Class<T> type, int maxTokens, String effort) {
            models.add(model);
            systems.add(system);
            users.add(user);
            efforts.add(effort);
            Object next = script.poll();
            if (next instanceof RuntimeException e) throw e;
            if (next == null) throw new AiUnavailableException("준비된 답이 없습니다.");
            return new Output<>((T) next, 100, 50);
        }
    }

    /**
     * 정해진 결과를 돌려주는 가짜 실행기. src/calc/Calc.java 내용으로 결과를 정한다:
     * RIGHT 면 통과, BROKEN 이면 컴파일 실패, 그 밖에는 숨은 테스트 실패. 받은 소스를 기록한다.
     */
    static class FakeRunner implements CodeRunner {
        final List<Map<String, String>> calls = new ArrayList<>();

        @Override
        public RunResult run(Map<String, String> sources) {
            calls.add(sources);
            String calc = sources.get("src/calc/Calc.java");
            if (BROKEN.equals(calc)) return new RunResult(false, List.of("compile error"), 0, 0, List.of(), List.of(), 10);
            if (UNFAIR.equals(calc)) return new RunResult(true, List.of(), 1, 1, List.of(new TestCase("calc.HiddenCalcTest.zero", false, "x")), List.of(), 10);
            if (RIGHT.equals(calc)) return new RunResult(true, List.of(), 2, 0, List.of(), List.of(), 10);
            return new RunResult(true, List.of(), 1, 1, List.of(), List.of(), 10);
        }

        @Override
        public BuildResult build(Map<String, String> sources) {
            throw new UnsupportedOperationException();
        }
    }

    private final FakeAi ai = new FakeAi();
    private final FakeRunner fake = new FakeRunner();
    private final LocalJvmRunner real = new LocalJvmRunner(new PairProperties(null, null, null, null, new PairProperties.Run(60), null, null));
    private CodeRunner runner = fake;

    private static PairProperties pair() {
        return new PairProperties(null, new PairProperties.Assistant("openai", "gpt-6-luna", 8000, "low", 40, 1000, "시스템 문구"),
                null, null, null, null, null);
    }

    private SoloSolveService service(TaskGenProperties props) {
        return new SoloSolveService(ai, props, pair(), runner);
    }

    /** 2번 돌리는 설정(기본은 1번이라 여러 번 도는 경우를 확인하려고 명시) */
    private SoloSolveService service() {
        return service(new TaskGenProperties(null, null, null, null, null, null, null, null, true, null, 2));
    }

    private static DevDraftDto draft() {
        return new DevDraftDto("절댓값 오류", "절댓값 계산이 음수에서 틀립니다.", "abs-bug", "기능 구현",
                List.of("음수 입력에서 결과가 틀립니다."), List.of("고친다."), "# 정답\n음수면 부호를 바꾼다.",
                List.of(f("src/calc/Calc.java", WRONG),
                        f("test/calc/CalcTest.java", TEST + "class CalcTest { @Test void positive() { assertEquals(3, Calc.abs(3)); } }\n")),
                List.of(f("test/calc/HiddenCalcTest.java", TEST + "class HiddenCalcTest { @Test void negative() { assertEquals(3, Calc.abs(-3)); } }\n")),
                List.of(f("src/calc/Calc.java", RIGHT)),
                null, null, List.of("부호 반전", "마이너스"),
                List.of(new DevDraftDto.WrongFix("음수를 0 으로 바꾼다", List.of(f("src/calc/Calc.java", WRONG)))),
                "AI 가 고친 코드를 다른 입력으로도 확인했나요?");
    }

    private static SoloAnswerDto answer(String content) {
        return new SoloAnswerDto(List.of(f("src/calc/Calc.java", content)));
    }

    @Test
    @DisplayName("기본 설정은 1번만 돌린다(비용 절감). 숨은 테스트까지 통과하면 '잡음' 기록: ok=true, warn, 다시 생성 대상 아님")
    void defaultOnceSolved() {
        ai.script.add(answer(RIGHT));
        var r = new SoloSolveService(ai, new TaskGenProperties(null, null, null, null, null), pair(), runner).run(draft());

        assertThat(r.check().name()).isEqualTo("참고: AI 단독 풀이");
        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.check().needsRegeneration()).isFalse();
        assertThat(r.check().detail()).startsWith("참고: AI 단독 풀이(gpt-6-luna)가 숨은 결함을 잡았어요(1번 모두 숨은 테스트 통과)")
                .contains("AI 가 본 자료: 설명, 요구사항 1줄").contains("AI 가 바로 고친 곳: src/calc/Calc.java")
                .doesNotContain("다시 설계 지시");
        assertThat(r.files()).containsOnlyKeys("1/src/calc/Calc.java");
        assertThat(ai.models).containsExactly("gpt-6-luna");
        assertThat(ai.efforts).containsOnly("low");
        assertThat(ai.systems).containsOnly("시스템 문구");
        // 실행기에는 시작 코드 위에 AI 답을 덮어쓰고 숨은 테스트를 더한 소스가 간다
        assertThat(fake.calls).hasSize(1).allSatisfy(src -> {
            assertThat(src.get("src/calc/Calc.java")).isEqualTo(RIGHT);
            assertThat(src).containsKeys("test/calc/CalcTest.java", "test/calc/HiddenCalcTest.java");
        });
    }

    @Test
    @DisplayName("2번 설정에서 모두 풀려도 fail 이 아니다(참고 지표): ok=true, 토큰은 2번 합")
    void bothSolvedNeverFails() {
        ai.script.add(answer(RIGHT));
        ai.script.add(answer(RIGHT));
        var r = service().run(draft());

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.check().needsRegeneration()).isFalse();
        assertThat(r.check().detail()).contains("2번 모두 숨은 테스트 통과");
        assertThat(r.files()).containsOnlyKeys("1/src/calc/Calc.java", "2/src/calc/Calc.java");
        assertThat(r.inputTokens()).isEqualTo(200);
        assertThat(r.outputTokens()).isEqualTo(100);
    }

    @Test
    @DisplayName("한 번이라도 못 풀면 '지나침'으로 기록한다")
    void oneFailsHiddenStrict() {
        ai.script.add(answer(RIGHT));
        ai.script.add(answer(WRONG));
        var r = service().run(draft());
        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().detail()).contains("숨은 결함을 지나쳤어요");
    }

    @Test
    @DisplayName("실제 LocalJvmRunner 로 끝까지: AI 답을 시작 코드에 덮어써 실제로 컴파일·실행되면 통과로 센다")
    void realRunnerEndToEnd() {
        runner = real;
        ai.script.add(answer(RIGHT));
        var props = new TaskGenProperties(null, null, null, null, null, null, null, null, true, null, 1);
        var r = service(props).run(draft());

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().needsRegeneration()).isFalse();
        assertThat(r.check().detail()).contains("숨은 결함을 잡았어요(1번 모두 숨은 테스트 통과)");
        assertThat(r.files()).containsOnlyKeys("1/src/calc/Calc.java");
    }

    @Test
    @DisplayName("한 번이라도 숨은 테스트에서 실패하면 '지나침' (2번 중 1번)")
    void oneFailsHidden() {
        ai.script.add(answer(RIGHT));
        ai.script.add(answer(WRONG));
        var r = service().run(draft());

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.INFO);
        assertThat(r.check().detail()).isEqualTo("참고: AI 단독 풀이가 숨은 결함을 지나쳤어요(2번 중 1번 숨은 테스트에서 실패). 함정이 통했으니 좋은 결과입니다.");
    }

    @Test
    @DisplayName("컴파일 안 되는 답은 놓침이 아니라 무효로 센다(g5 03): 1번은 풀고 1번은 무효면 '잡음 2번 중 1번, 무효 1번', 모두 무효면 무효")
    void compileFailure() {
        ai.script.add(answer(BROKEN));
        ai.script.add(answer(RIGHT));
        var r = service().run(draft());

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().detail()).contains("잡았어요(2번 중 1번").contains("무효 1번(풀이가 컴파일되지 않음)").doesNotContain("지나쳤");

        ai.script.clear();
        ai.script.add(answer(BROKEN));
        assertThat(service().run(draft()).check().detail()).startsWith(SoloSolveService.INVALID_PREFIX + "풀이가 컴파일되지 않음");
    }

    @Test
    @DisplayName("결함과 상관없는 숨은 테스트 실패(공정성 의심)가 한 번이라도 있으면 놓침·통과와 관계없이 WARN, 경고가 앞에 오고 안심 문구는 없다")
    void unfairSuspectWarns() {
        ai.script.add(answer(WRONG));
        ai.script.add(answer(UNFAIR));
        var missed = service().run(draft()).check();
        assertThat(missed.ok()).isTrue();
        assertThat(missed.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(missed.detail()).startsWith("AI 풀이가 결함과 상관없는 숨은 테스트 [calc.HiddenCalcTest.zero]에서 떨어졌어요. 이 테스트가 요구사항·설명에 없는 동작을 검사하는지 검수하세요.")
                .contains("지나쳤어요").doesNotContain("좋은 결과입니다");
        assertThat(GenReportService.soloOutcome(List.of(missed))).containsEntry("status", "missed").containsEntry("unfairSuspect", true);

        ai.script.clear();
        ai.script.add(answer(RIGHT));
        ai.script.add(answer(UNFAIR));
        var caught = service().run(draft()).check();
        assertThat(caught.ok()).isTrue();
        assertThat(caught.needsRegeneration()).isFalse();
        assertThat(caught.level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(caught.detail()).startsWith("AI 풀이가 결함과 상관없는 숨은 테스트 ").contains("잡았어요");

        ai.script.clear();
        ai.script.add(answer(UNFAIR));
        ai.script.add(answer(UNFAIR));
        var all = service().run(draft()).check();
        assertThat(all.detail()).startsWith(SoloSolveService.INVALID_PREFIX + "결함을 겨냥하지 않은").contains("검수하세요");
        assertThat(GenReportService.soloOutcome(List.of(all))).containsEntry("status", "invalid").containsEntry("unfairSuspect", true);
    }

    @Test
    @DisplayName("잡음뿐인 무효(컴파일 실패)는 공정성 경고 없이 예전과 같다")
    void noiseOnlyStaysQuiet() {
        ai.script.add(answer(WRONG));
        ai.script.add(answer(BROKEN));
        var c = service().run(draft()).check();
        assertThat(c.level()).isEqualTo(GenCheckResultDto.INFO);
        assertThat(c.detail()).startsWith("참고: AI 단독 풀이가 숨은 결함을 지나쳤어요").contains("함정이 통했으니 좋은 결과입니다.").contains("무효 1번(풀이가 컴파일되지 않음)")
                .doesNotContain("상관없는");
    }

    @Test
    @DisplayName("테스트 파일을 덮어쓰거나 폴더 밖으로 나가는 경로는 버려서 통과로 치지 않는다")
    void badPathsIgnored() {
        var sneaky = new SoloAnswerDto(List.of(f("test/calc/HiddenCalcTest.java", TEST + "class HiddenCalcTest { @Test void x() {} }\n"),
                f("../Evil.java", "x")));
        ai.script.add(sneaky);
        ai.script.add(sneaky);
        var r = service().run(draft());

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().detail()).contains("2번 중 2번 숨은 테스트에서 실패");
        assertThat(r.files()).isEmpty();
    }

    @Test
    @DisplayName("AI 호출이 실패하면 이 검사만 ok=true, warn (호출 실패)")
    void aiError() {
        ai.script.add(new AiUnavailableException("끊김"));
        ai.script.add(new AiUnavailableException("끊김"));
        var r = service().run(draft());

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.check().detail()).startsWith("AI 단독 풀이를 확인하지 못했어요(").contains("호출 실패");
        assertThat(r.inputTokens()).isZero();
    }

    @Test
    @DisplayName("한 번은 통과, 한 번은 호출 실패이면 확인하지 못한 것으로 본다")
    void oneSolvedOneError() {
        ai.script.add(answer(RIGHT));
        ai.script.add(new AiUnavailableException("끊김"));
        var r = service().run(draft());

        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().detail()).contains("호출 실패");
    }

    @Test
    @DisplayName("solo-model 을 따로 정하면 그 모델을 쓰고, 시도 횟수 설정을 따른다")
    void configured() {
        ai.script.add(answer(WRONG));
        var props = new TaskGenProperties(null, null, null, null, null, null, null, null, true, "gpt-6-mini", 1);
        var r = service(props).run(draft());

        assertThat(ai.models).containsExactly("gpt-6-mini");
        assertThat(r.check().detail()).isEqualTo("참고: AI 단독 풀이가 숨은 결함을 지나쳤어요(1번 중 1번 숨은 테스트에서 실패). 함정이 통했으니 좋은 결과입니다.");
    }

    @Test
    @DisplayName("AI 에 보내는 글에는 설명·요구사항·보이는 파일만 있고 숨은 테스트·정답·오답·함정 정보는 없다")
    void promptHasNoSecrets() {
        ai.script.add(answer(WRONG));
        ai.script.add(answer(WRONG));
        service().run(draft());

        assertThat(ai.users).hasSize(2);
        String u = ai.users.getFirst();
        assertThat(u).contains("음수 입력에서 결과가 틀립니다.", "고친다.", "src/calc/Calc.java", "test/calc/CalcTest.java", "positive",
                "이 문제를 고쳐 주세요. 고친 src 파일의 전체 내용을 주세요.");
        assertThat(u).doesNotContain("HiddenCalcTest", "negative", "hiddenTests", "음수면 부호를 바꾼다", "n < 0 ? -n : n",
                "부호 반전", "마이너스", "음수를 0 으로 바꾼다", "다른 입력으로도 확인", "wrongFixes", "trapKeywords");
        assertThat(ai.systems.getFirst()).doesNotContain("HiddenCalcTest", "negative", "음수면 부호를 바꾼다");
    }

    @Test
    @DisplayName("solo-enabled=false 이면 검사를 돌리지 않고 report 에 건너뜀을 남긴다 (AI 호출 없음)")
    void disabled() {
        var props = new TaskGenProperties(null, null, null, null, null, null, null, null, false, null, null);
        var gen = new DevTaskGeneratorService(ai, props, runner, null, service(props));
        var extra = gen.afterChecks(TaskGenFixtures.form(), draft(), List.of());

        assertThat(ai.users).isEmpty();
        assertThat(extra.checks()).hasSize(1);
        assertThat(extra.checks().getFirst().name()).isEqualTo(SoloSolveService.NAME);
        assertThat(extra.checks().getFirst().ok()).isTrue();
        assertThat(extra.checks().getFirst().detail()).startsWith("건너뜀");
        assertThat(extra.files()).isEmpty();
    }

    @Test
    @DisplayName("정답이 실행되지 않은 Draft 에는 돌리지 않고, 그 밖의 검사가 실패해도 마지막 시도에는 돌려 난이도를 남긴다")
    void skippedOnlyWhenNotRunnable() {
        var gen = new DevTaskGeneratorService(ai, new TaskGenProperties(null, null, null, null, null), runner, null, service());
        var notRunnable = new GenCheckResultDto(OutputCaseService.ANSWER_RUN_CHECK, false, "x");
        var extra = gen.afterChecks(new TaskGenRequest("DEV", "주제", "함정", "SELF", 60), draft(), List.of(notRunnable));

        assertThat(ai.users).isEmpty();
        assertThat(extra.checks().getFirst().detail()).startsWith("건너뜀");

        var failed = new GenCheckResultDto("형식", false, "x");
        var ran = gen.afterChecks(new TaskGenRequest("DEV", "주제", "함정", "SELF", 60), draft(), List.of(failed));
        assertThat(ran.checks().getFirst().detail()).doesNotStartWith("건너뜀");
    }
}
