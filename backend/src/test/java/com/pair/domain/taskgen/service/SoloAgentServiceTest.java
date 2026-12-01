package com.pair.domain.taskgen.service;

import static com.pair.domain.taskgen.service.TaskGenFixtures.f;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.domain.taskgen.dto.BizDraftDto;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import com.pair.domain.taskgen.dto.SoloBizAnswerDto;
import com.pair.global.config.AgentProperties;
import com.pair.global.config.PairProperties;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.ai.AiUnavailableException;
import com.pair.infra.ai.ModelClient;
import com.pair.infra.sandbox.CodeRunner;

/**
 * 풀어 보기 에이전트(solo-solver): 가짜 모델이 정해 둔 순서로 도구를 부른다(실제 호출·컴파일 없음).
 * 응시 화면 같은 제한(질문 수·질문당 파일 수·글자 수), 숨은 자료 비노출, 끝내기 읽기, 꺼짐·실패 시 기존 한 번 풀이를 확인한다.
 */
class SoloAgentServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TEST = "package calc;\nimport static org.junit.jupiter.api.Assertions.assertEquals;\nimport org.junit.jupiter.api.Test;\n";
    private static final String RIGHT = "package calc;\npublic class Calc { public static int abs(int n) { return n < 0 ? -n : n; } }\n";
    private static final String WRONG = "package calc;\npublic class Calc { public static int abs(int n) { return n; } }\n";
    private static final String HIDDEN = TEST + "class HiddenCalcTest { @Test void negativeSecretCase() { assertEquals(3, Calc.abs(-3)); } }\n";
    private static final AiLimitsDto LIMITS = new AiLimitsDto(2, 1, 8000);

    ModelClient model;
    List<List<ModelClient.StepMessage>> seen;
    Deque<Function<List<ModelClient.StepMessage>, ModelClient.StepResult>> script;
    List<List<ModelClient.ToolSpec>> seenTools;

    @BeforeEach
    void setUp() {
        model = mock(ModelClient.class);
        seen = new ArrayList<>();
        seenTools = new ArrayList<>();
        script = new ArrayDeque<>();
        when(model.step(any(), any(), any(), any(), anyInt(), any())).thenAnswer(i -> {
            List<ModelClient.StepMessage> msgs = new ArrayList<>((List<ModelClient.StepMessage>) i.getArgument(2));
            seen.add(msgs);
            seenTools.add(i.getArgument(3));
            var next = script.poll();
            if (next == null) throw new IllegalStateException("script is empty");
            return next.apply(msgs);
        });
    }

    // ── 도우미 ─────────────────────────────

    /** save 가 받은 것을 그대로 돌려주는 가짜 저장소 */
    @SuppressWarnings("unchecked")
    static <T> T repo(Class<T> type) {
        T r = mock(type);
        try {
            type.getMethod("save", Object.class);
        } catch (NoSuchMethodException ignored) {
            // JpaRepository.save 는 제네릭이라 Object 로 찾는다
        }
        when(((org.springframework.data.repository.CrudRepository<Object, Object>) r).save(any())).thenAnswer(i -> i.getArgument(0));
        return r;
    }

    static ModelClient.StepResult calls(ModelClient.ToolCall... c) {
        return new ModelClient.StepResult("", List.of(c), 1000, 100, 0, "tool_calls");
    }

    static ModelClient.ToolCall call(String id, String name, String args) {
        return new ModelClient.ToolCall(id, name, args);
    }

    static String json(Object o) {
        try {
            return JSON.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 마지막 대화 묶음의 도구 결과 글들 */
    static List<String> lastResults(List<ModelClient.StepMessage> msgs) {
        var last = msgs.getLast();
        return last.toolResults().stream().map(r -> (r.error() ? "ERROR:" : "") + r.content()).toList();
    }

    static String everything(List<List<ModelClient.StepMessage>> seen) {
        StringBuilder sb = new StringBuilder();
        for (var msgs : seen) {
            for (var m : msgs) {
                sb.append(m.text()).append('\n');
                for (var r : m.toolResults()) sb.append(r.content()).append('\n');
            }
        }
        return sb.toString();
    }

    private static PairProperties pair() {
        return new PairProperties(null, new PairProperties.Assistant("openai", "gpt-6-luna", 8000, "low", 40, 1000, "시스템 문구"), null, null, null, null, null);
    }

    private SoloAgentService agent(boolean enabled, CodeRunner code) {
        AgentRunnerService runner = new AgentRunnerService(new AgentDefinitionService(JSON), List.of(), model, new AgentSchemaService(),
                repo(AgentRunRepository.class), repo(AgentStepRepository.class), JSON);
        return new SoloAgentService(runner, new AgentDefinitionService(JSON), new AgentProperties(null, new AgentProperties.Flag(enabled)), pair());
    }

    // ── 가짜 AI·실행기(기존 한 번 풀이) ─────────────────────────────

    static class FakeAi implements TaskGenAiService {
        final Deque<Object> script = new ArrayDeque<>();
        int calls;

        @Override
        public <T> Output<T> generate(String model, String system, String user, Class<T> type) {
            return generate(model, system, user, type, 0, "");
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Output<T> generate(String m, String system, String user, Class<T> type, int maxTokens, String effort) {
            calls++;
            Object next = script.poll();
            if (next instanceof RuntimeException e) throw e;
            if (next == null) throw new AiUnavailableException("준비된 답이 없습니다.");
            return new Output<>((T) next, 100, 50);
        }
    }

    /** src/calc/Calc.java 내용으로 결과를 정한다: RIGHT 면 통과(숨은 테스트가 있으면 둘 다), 아니면 실패 1개 */
    static class FakeRunner implements CodeRunner {
        final List<Map<String, String>> calls = new ArrayList<>();

        @Override
        public RunResult run(Map<String, String> sources) {
            calls.add(new java.util.LinkedHashMap<>(sources));
            if (RIGHT.equals(sources.get("src/calc/Calc.java"))) return new RunResult(true, List.of(), 2, 0, List.of(), List.of(), 10);
            return new RunResult(true, List.of(), 1, 1, List.of(new TestCase("calc.CalcTest.positive", true, ""), new TestCase("calc.CalcTest.negative", false, "expected 3 but was -3")),
                    List.of(), 10);
        }

        @Override
        public BuildResult build(Map<String, String> sources) {
            throw new UnsupportedOperationException();
        }
    }

    private static DevDraftDto devDraft() {
        return new DevDraftDto("절댓값 오류", "요약", "abs-bug", "기능 구현", List.of("음수 입력에서 결과가 틀립니다."), List.of("고친다."), "# 정답 비밀 설명\n음수면 부호를 바꾼다.",
                List.of(f("src/calc/Calc.java", WRONG), f("test/calc/CalcTest.java", TEST + "class CalcTest { @Test void positive() { assertEquals(3, Calc.abs(3)); } }\n")),
                List.of(f("test/calc/HiddenCalcTest.java", HIDDEN)), List.of(f("src/calc/Calc.java", RIGHT)), null, null, List.of("부호반전비밀핵심어"),
                List.of(new DevDraftDto.WrongFix("비밀 오답 사유", List.of(f("src/calc/Calc.java", WRONG)))), "후속 질문");
    }

    private static BizDraftDto bizDraft() {
        return BizFixtures.good("biz-agent");
    }

    // ── 비개발 ─────────────────────────────

    @Test
    @DisplayName("BIZ: 질문당 파일 수 한도를 넘는 열기는 거절되고, 끝내기 답이 문항 번호로 모인다. 도구는 read_file 과 submit_answer 뿐이고 정답·함정·체크리스트는 안 보인다")
    void bizLimitsAndNoSecrets() {
        BizDraftDto d = bizDraft();
        String p1 = d.documents().get(0).path();
        String p2 = d.documents().get(1).path();
        script.add(m -> calls(call("a", "read_file", json(Map.of("path", p1))), call("b", "read_file", json(Map.of("path", p2)))));
        script.add(m -> {
            // 두 열기는 동시에 돌아 어느 쪽이 먼저 자리를 얻는지는 정해지지 않는다: 하나만 열리고 하나는 한도로 거절된다
            assertThat(lastResults(m).stream().filter(x -> x.startsWith("ERROR:")).toList()).hasSize(1).allSatisfy(x -> assertThat(x).contains("maximum"));
            return calls(call("c", "submit_answer", json(Map.of("answers", List.of(Map.of("no", 1, "answer", "1"), Map.of("no", 2, "answer", "2"),
                    Map.of("no", 3, "answer", "21080"), Map.of("no", 4, "answer", "2000"))))));
        });

        var r = agent(true, null).solveBiz(d, new AiLimitsDto(2, 1, 8000));

        assertThat(r.solve().decided()).as(String.valueOf(r.solve().reason())).isTrue();
        assertThat(r.items()).hasSize(4);
        assertThat(r.solve().readFiles()).hasSize(1).isSubsetOf(p1, p2);
        assertThat(r.solve().questions()).isEqualTo(1);
        assertThat(seenTools.getFirst().stream().map(ModelClient.ToolSpec::name).toList()).containsExactlyInAnyOrder("read_file", "submit_answer");
        // 파일을 열기 전(첫 요청)에는 자료 본문·정답 키·체크리스트·함정 근거가 어디에도 없다. 파일 본문은 열어야만 보인다
        String first = everything(seen.subList(0, 1)) + seenTools.getFirst();
        assertThat(first).doesNotContain(d.checklist().substring(0, 20)).doesNotContain(BizFixtures.EVIDENCE).doesNotContain("체크리스트");
        String all = everything(seen);
        assertThat(all).contains(p1).contains(p2); // 파일 목록(경로)은 보인다
    }

    @Test
    @DisplayName("BIZ: 질문(파일을 여는 모델 단계)은 turns 번까지다. 넘으면 열기가 거절된다")
    void bizQuestionLimit() {
        BizDraftDto d = bizDraft();
        String p1 = d.documents().getFirst().path();
        script.add(m -> calls(call("a", "read_file", json(Map.of("path", p1)))));
        script.add(m -> calls(call("b", "read_file", json(Map.of("path", p1)))));
        script.add(m -> calls(call("c", "read_file", json(Map.of("path", p1)))));
        script.add(m -> {
            assertThat(lastResults(m).getFirst()).startsWith("ERROR:").contains("all 2 questions");
            return calls(call("d", "submit_answer", json(Map.of("answers", List.of(Map.of("no", 1, "answer", "1"))))));
        });

        var r = agent(true, null).solveBiz(d, new AiLimitsDto(2, 3, 8000));

        assertThat(r.solve().decided()).as(String.valueOf(r.solve().reason())).isTrue();
        assertThat(r.solve().questions()).isEqualTo(2);
    }

    @Test
    @DisplayName("BIZ: 글자 한도(contextChars)를 넘는 파일은 잘려서 보인다")
    void bizCharLimit() {
        BizDraftDto d = bizDraft();
        String p1 = d.documents().getFirst().path();
        script.add(m -> calls(call("a", "read_file", json(Map.of("path", p1)))));
        script.add(m -> {
            assertThat(lastResults(m).getFirst()).contains("[cut:");
            return calls(call("b", "submit_answer", json(Map.of("answers", List.of()))));
        });

        var r = agent(true, null).solveBiz(d, new AiLimitsDto(3, 3, 50));

        assertThat(r.solve().decided()).as(String.valueOf(r.solve().reason())).isTrue();
    }

    @Test
    @DisplayName("BIZ 서비스: 켜져 있고 에이전트가 끝내면 한 번 풀이(고르기·풀기)를 부르지 않고 같은 이름의 검사로 채점한다")
    void bizServiceUsesAgent() {
        BizDraftDto d = bizDraft();
        script.add(m -> calls(call("b", "submit_answer", json(Map.of("answers", List.of(Map.of("no", 1, "answer", "1"), Map.of("no", 2, "answer", "2"),
                Map.of("no", 3, "answer", "21080"), Map.of("no", 4, "answer", "2000")))))));
        FakeAi ai = new FakeAi();
        var svc = new BizSoloSolveService(ai, new TaskGenProperties(null, null, null, null, null), pair(), agent(true, null));

        var r = svc.run(d, AiLimitsDto.forMinutes(20));

        assertThat(ai.calls).isZero();
        assertThat(r.check().name()).isEqualTo(BizSoloSolveService.NAME);
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().detail()).contains("숨은 결함을 잡았어요").contains("에이전트(gpt-6-luna)");
        assertThat(r.inputTokens()).isEqualTo(1000);
    }

    @Test
    @DisplayName("BIZ 서비스: 꺼져 있으면 에이전트 모델을 부르지 않고 기존 한 번 풀이만 쓴다")
    void bizServiceOff() {
        BizDraftDto d = bizDraft();
        FakeAi ai = new FakeAi();
        ai.script.add(BizFixtures.solo("1", "2", "21080", "2000"));
        var svc = new BizSoloSolveService(ai, new TaskGenProperties(null, null, null, null, null), pair(), agent(false, null));

        var r = svc.run(d);

        assertThat(r.check().name()).isEqualTo(BizSoloSolveService.NAME);
        assertThat(ai.calls).isPositive();
        assertThat(seen).isEmpty();
    }

    @Test
    @DisplayName("BIZ 서비스: 에이전트가 끝내지 못하면(모델 오류) 기존 한 번 풀이로 바꾸고 이유를 적는다. 예외는 없다")
    void bizServiceFallsBack() {
        BizDraftDto d = bizDraft();
        script.add(m -> {
            throw new AiUnavailableException("boom");
        });
        FakeAi ai = new FakeAi();
        ai.script.add(BizFixtures.solo("1", "2", "21080", "2000"));
        var svc = new BizSoloSolveService(ai, new TaskGenProperties(null, null, null, null, null), pair(), agent(true, null));

        var r = svc.run(d);

        assertThat(ai.calls).isPositive();
        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().detail()).contains("풀어 보기 에이전트가 끝내지 못해");
    }

    // ── 개발 ─────────────────────────────

    @Test
    @DisplayName("DEV: 고치고 공개 테스트를 돌리는 동안 숨은 테스트·정답·오답 사유·함정 핵심어는 모델에게도 실행에도 가지 않는다")
    void devHidesAnswerMaterial() {
        FakeRunner run = new FakeRunner();
        script.add(m -> calls(call("a", "read_file", json(Map.of("path", "src/calc/Calc.java")))));
        script.add(m -> calls(call("b", "edit_file", json(Map.of("path", "src/calc/Calc.java", "content", RIGHT))), call("c", "run_public_tests", "{}")));
        script.add(m -> calls(call("d", "submit_answer", json(Map.of("note", "fixed")))));

        var r = agent(true, run).solveDev(devDraft(), new AiLimitsDto(3, 2, 8000), run);

        assertThat(r.solve().decided()).as(String.valueOf(r.solve().reason())).isTrue();
        assertThat(r.files()).containsOnlyKeys("src/calc/Calc.java");
        String all = everything(seen);
        assertThat(all).doesNotContain("HiddenCalcTest").doesNotContain("negativeSecretCase").doesNotContain("비밀 설명").doesNotContain("비밀 오답 사유").doesNotContain("부호반전비밀핵심어");
        assertThat(run.calls).isNotEmpty().allSatisfy(s -> assertThat(s).doesNotContainKey("test/calc/HiddenCalcTest.java"));
        assertThat(seenTools.getFirst().stream().map(ModelClient.ToolSpec::name).toList()).containsExactlyInAnyOrder("read_file", "edit_file", "compile", "run_public_tests", "submit_answer");
    }

    @Test
    @DisplayName("DEV: test/ 파일은 고칠 수 없다(오류 결과). 고치지 않고 끝내면 빈 답(놓침)")
    void devCannotEditTests() {
        script.add(m -> calls(call("a", "edit_file", json(Map.of("path", "test/calc/CalcTest.java", "content", "x")))));
        script.add(m -> {
            assertThat(lastResults(m).getFirst()).startsWith("ERROR:").contains("src/");
            return calls(call("b", "submit_answer", json(Map.of("note", "none"))));
        });

        var r = agent(true, new FakeRunner()).solveDev(devDraft(), LIMITS, new FakeRunner());

        assertThat(r.solve().decided()).as(String.valueOf(r.solve().reason())).isTrue();
        assertThat(r.files()).isEmpty();
    }

    @Test
    @DisplayName("DEV 서비스: 에이전트가 고친 파일을 숨은 테스트로 채점한다(기존과 같은 검사 이름). 한 번 풀이 호출은 없다")
    void devServiceGradesAgentFix() {
        FakeRunner run = new FakeRunner();
        script.add(m -> calls(call("b", "edit_file", json(Map.of("path", "src/calc/Calc.java", "content", RIGHT)))));
        script.add(m -> calls(call("c", "submit_answer", json(Map.of("note", "ok")))));
        FakeAi ai = new FakeAi();
        var svc = new SoloSolveService(ai, new TaskGenProperties(null, null, null, null, null), pair(), run, agent(true, run));

        var r = svc.run(devDraft(), LIMITS);

        assertThat(ai.calls).isZero();
        assertThat(r.check().name()).isEqualTo(SoloSolveService.NAME);
        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().level()).isEqualTo(GenCheckResultDto.WARN);
        assertThat(r.check().detail()).contains("숨은 결함을 잡았어요").contains("에이전트(gpt-6-luna)");
        assertThat(run.calls.getLast()).containsKey("test/calc/HiddenCalcTest.java"); // 채점 실행에는 숨은 테스트가 들어간다
        assertThat(r.files()).containsKey("1/src/calc/Calc.java");
    }

    @Test
    @DisplayName("DEV 서비스: 못 고치고 끝내면 '숨은 결함을 지나쳤어요'(경고)로 기록한다. 에이전트가 예산을 다 써도(끝내지 못함) 예외 없이 한 번 풀이로 바꾼다")
    void devServiceBudgetFallsBack() {
        FakeRunner run = new FakeRunner();
        for (int i = 0; i < 40; i++) script.add(m -> calls(call("x" + System.nanoTime(), "run_public_tests", "{}")));
        FakeAi ai = new FakeAi();
        ai.script.add(new com.pair.domain.taskgen.dto.SoloAnswerDto(List.of(f("src/calc/Calc.java", RIGHT))));
        var svc = new SoloSolveService(ai, new TaskGenProperties(null, null, null, null, null), pair(), run, agent(true, run));

        var r = svc.run(devDraft(), new AiLimitsDto(1, 2, 8000));

        assertThat(ai.calls).isPositive(); // 한 번 풀이(고르기·풀기)로 바뀜
        assertThat(r.check().ok()).isTrue();
        assertThat(r.check().detail()).contains("풀어 보기 에이전트가 끝내지 못해");
    }

    @Test
    @DisplayName("DEV 서비스: 꺼져 있으면 에이전트를 안 부르고 기존 방식 그대로")
    void devServiceOff() {
        FakeRunner run = new FakeRunner();
        FakeAi ai = new FakeAi();
        ai.script.add(new com.pair.domain.taskgen.dto.SoloAnswerDto(List.of(f("src/calc/Calc.java", RIGHT))));
        var svc = new SoloSolveService(ai, new TaskGenProperties(null, null, null, null, null), pair(), run, agent(false, run));

        var r = svc.run(devDraft(), LIMITS);

        assertThat(seen).isEmpty();
        assertThat(r.check().ok()).isTrue();
        assertThat(ai.calls).isPositive();
    }

    @SuppressWarnings("unused")
    private static SoloBizAnswerDto unused() {
        return null;
    }
}
