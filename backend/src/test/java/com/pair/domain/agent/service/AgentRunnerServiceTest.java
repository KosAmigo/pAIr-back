package com.pair.domain.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentBudgetDto;
import com.pair.domain.agent.dto.AgentDefinitionDto;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.entity.AgentRun;
import com.pair.domain.agent.entity.AgentStep;
import com.pair.domain.agent.exception.AgentDefinitionException;
import com.pair.domain.agent.exception.AgentToolException;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.infra.ai.AiUnavailableException;
import com.pair.infra.ai.ModelClient;

/** 에이전트 실행 루프: 가짜 모델(Mockito)이 정해 둔 순서로 도구를 부르게 해서 끝내기, 예산, 도구 오류, 병렬 호출, 허용 도구를 확인한다(스프링·실제 호출 없음) */
class AgentRunnerServiceTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final String ECHO_SCHEMA = "{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}},\"required\":[\"text\"],\"additionalProperties\":false}";
    static final JsonNode VERDICT_SCHEMA = schema("{\"type\":\"object\",\"properties\":{\"ok\":{\"type\":\"boolean\"},\"note\":{\"type\":\"string\"}},\"required\":[\"ok\"],\"additionalProperties\":false}");

    ModelClient model;
    AgentRunRepository runs;
    AgentStepRepository steps;
    List<AgentStep> savedSteps;
    List<AgentRun> savedRuns;
    /** 모델에게 간 요청(그때의 대화 복사본)과 도구 목록 */
    List<List<ModelClient.StepMessage>> seenMessages;
    List<List<ModelClient.ToolSpec>> seenTools;
    java.util.Deque<Function<Integer, ModelClient.StepResult>> script;
    AtomicLong clock;

    @BeforeEach
    void setUp() {
        model = mock(ModelClient.class);
        runs = mock(AgentRunRepository.class);
        steps = mock(AgentStepRepository.class);
        savedSteps = new ArrayList<>();
        savedRuns = new ArrayList<>();
        seenMessages = new ArrayList<>();
        seenTools = new ArrayList<>();
        script = new java.util.ArrayDeque<>();
        clock = new AtomicLong(0);
        when(runs.save(any())).thenAnswer(i -> {
            savedRuns.add(i.getArgument(0));
            return i.getArgument(0);
        });
        when(steps.save(any())).thenAnswer(i -> {
            savedSteps.add(i.getArgument(0));
            return i.getArgument(0);
        });
        when(model.step(any(), any(), any(), any(), anyInt(), any())).thenAnswer(i -> {
            seenMessages.add(new ArrayList<>((List<ModelClient.StepMessage>) i.getArgument(2)));
            seenTools.add(i.getArgument(3));
            var next = script.poll();
            if (next == null) throw new IllegalStateException("script is empty");
            return next.apply(seenMessages.size());
        });
    }

    static JsonNode schema(String s) {
        try {
            return JSON.readTree(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static AgentToolDto tool(String name, Function<JsonNode, String> handler) {
        return new AgentToolDto(name, "test tool " + name, ECHO_SCHEMA, handler);
    }

    static AgentDefinitionDto def(AgentBudgetDto budget, String... tools) {
        return new AgentDefinitionDto("test-agent", "claude-haiku-5-5", "low", 1000, List.of(tools), budget, VERDICT_SCHEMA, "You are a test agent.");
    }

    static final AgentBudgetDto BIG = new AgentBudgetDto(10, 30, 1_000_000, 100);

    AgentRunnerService runner(AgentToolDto... tools) {
        AgentToolService svc = () -> List.of(tools);
        return new AgentRunnerService(null, List.of(svc), model, new AgentSchemaService(), runs, steps, JSON, clock::get);
    }

    static ModelClient.StepResult calls(long in, long out, ModelClient.ToolCall... c) {
        return new ModelClient.StepResult("", List.of(c), in, out, 0, "tool_use");
    }

    static ModelClient.ToolCall call(String id, String name, String args) {
        return new ModelClient.ToolCall(id, name, args);
    }

    static ModelClient.ToolCall verdict(String id, String args) {
        return call(id, "submit_verdict", args);
    }

    @Test
    @DisplayName("도구를 쓰고 submit_verdict 를 부르면 끝나고, 판정 JSON·토큰·단계가 결과와 기록에 남는다")
    void endsOnSubmitVerdict() {
        script.add(n -> calls(100, 10, call("c1", "echo", "{\"text\":\"hi\"}")));
        script.add(n -> calls(150, 20, verdict("c2", "{\"ok\":true,\"note\":\"done\"}")));

        var r = runner(tool("echo", a -> "echo:" + a.get("text").asText())).run(def(BIG, "echo"), "판단해 줘");

        assertThat(r.decided()).isTrue();
        assertThat(r.verdict().get("note").asText()).isEqualTo("done");
        assertThat(r.reason()).isNull();
        assertThat(r.steps()).isEqualTo(2);
        assertThat(r.toolCalls()).isEqualTo(2);
        assertThat(r.inputTokens()).isEqualTo(250);
        assertThat(r.outputTokens()).isEqualTo(30);
        // 둘째 호출에는 첫 도구 결과가 붙어 있다
        var second = seenMessages.get(1);
        assertThat(second).extracting(ModelClient.StepMessage::role).containsExactly("user", "assistant", "tool");
        assertThat(second.get(2).toolResults().get(0).content()).isEqualTo("echo:hi");
        assertThat(second.get(2).toolResults().get(0).callId()).isEqualTo("c1");
        // 기록: 실행 1건(DECIDED), 단계 2건(도구 echo, submit_verdict)
        assertThat(savedRuns.get(savedRuns.size() - 1).getStatus()).isEqualTo(AgentRun.Status.DECIDED);
        assertThat(savedRuns.get(0).getVerdict()).contains("done");
        assertThat(savedSteps).extracting(AgentStep::getToolName).containsExactly("echo", "submit_verdict");
        assertThat(savedSteps.get(0).getInputTokens()).isEqualTo(100);
        assertThat(savedSteps.get(0).getToolInput()).contains("hi");
    }

    @Test
    @DisplayName("스키마에 안 맞는 판정은 오류 결과로 돌려보내고, 고쳐 다시 내면 끝난다")
    void invalidVerdictIsReturnedAsError() {
        script.add(n -> calls(10, 1, verdict("v1", "{\"note\":\"ok 빠짐\",\"extra\":1}")));
        script.add(n -> calls(10, 1, verdict("v2", "{\"ok\":false}")));

        var r = runner().run(def(BIG), "x");

        assertThat(r.decided()).isTrue();
        assertThat(r.verdict().get("ok").asBoolean()).isFalse();
        var errorResult = seenMessages.get(1).get(2).toolResults().get(0);
        assertThat(errorResult.error()).isTrue();
        assertThat(errorResult.content()).contains("missing required property 'ok'").contains("unknown property 'extra'");
    }

    @Test
    @DisplayName("단계 예산: 판정 없이 계속 도구만 부르면 상한에서 '판정 못 함'으로 끝난다")
    void stopsAtStepBudget() {
        for (int i = 0; i < 10; i++) script.add(n -> calls(10, 1, call("c" + n, "echo", "{\"text\":\"again\"}")));

        var r = runner(tool("echo", a -> "x")).run(def(new AgentBudgetDto(3, 30, 1_000_000, 100), "echo"), "x");

        assertThat(r.decided()).isFalse();
        assertThat(r.verdict()).isNull();
        assertThat(r.reason()).contains("step budget");
        assertThat(r.steps()).isEqualTo(3);
        assertThat(savedRuns.get(savedRuns.size() - 1).getStatus()).isEqualTo(AgentRun.Status.UNDECIDED);
        assertThat(savedRuns.get(savedRuns.size() - 1).getReason()).contains("step budget");
    }

    @Test
    @DisplayName("도구 호출 예산: 한 턴에 부를 도구가 상한을 넘기면 실행하지 않고 끝낸다")
    void stopsAtToolCallBudget() {
        script.add(n -> calls(10, 1, call("a", "echo", "{\"text\":\"1\"}"), call("b", "echo", "{\"text\":\"2\"}"), call("c", "echo", "{\"text\":\"3\"}")));
        AtomicInteger ran = new AtomicInteger();

        var r = runner(tool("echo", a -> {
            ran.incrementAndGet();
            return "x";
        })).run(def(new AgentBudgetDto(10, 2, 1_000_000, 100), "echo"), "x");

        assertThat(r.decided()).isFalse();
        assertThat(r.reason()).contains("tool call budget");
        assertThat(ran.get()).isZero();
    }

    @Test
    @DisplayName("토큰 예산: 지금까지 쓴 입력+출력 토큰이 상한을 넘으면 끝낸다")
    void stopsAtTokenBudget() {
        script.add(n -> calls(900, 200, call("a", "echo", "{\"text\":\"1\"}")));

        var r = runner(tool("echo", a -> "x")).run(def(new AgentBudgetDto(10, 30, 1000, 100), "echo"), "x");

        assertThat(r.decided()).isFalse();
        assertThat(r.reason()).contains("token budget");
        assertThat(r.inputTokens()).isEqualTo(900);
    }

    @Test
    @DisplayName("시간 예산: 시계가 상한을 넘으면 다음 모델 호출 전에 끝낸다")
    void stopsAtTimeBudget() {
        script.add(n -> {
            clock.addAndGet(70_000_000_000L); // 모델 호출에 70초가 걸렸다고 친다
            return calls(10, 1, call("a", "echo", "{\"text\":\"1\"}"));
        });

        var r = runner(tool("echo", a -> "x")).run(def(new AgentBudgetDto(10, 30, 1_000_000, 60), "echo"), "x");

        assertThat(r.decided()).isFalse();
        assertThat(r.reason()).contains("time budget");
        assertThat(seenMessages).hasSize(1);
    }

    @Test
    @DisplayName("도구 오류는 루프 밖으로 안 나가고 오류 결과로 모델에게 돌아간다(예상한 오류, 뜻밖의 예외, 모르는 도구, 잘못된 입력 모두)")
    void toolErrorsGoBackToTheModel() {
        script.add(n -> calls(10, 1,
                call("e1", "boom", "{\"text\":\"a\"}"),
                call("e2", "crash", "{\"text\":\"a\"}"),
                call("e3", "nothere", "{}"),
                call("e4", "boom", "{\"wrong\":1}"),
                call("e5", "boom", "not json")));
        script.add(n -> calls(10, 1, verdict("v", "{\"ok\":true}")));

        var r = runner(tool("boom", a -> {
            throw new AgentToolException("No such attempt: 9");
        }), tool("crash", a -> {
            throw new IllegalStateException("db down");
        })).run(def(BIG, "boom", "crash"), "x");

        assertThat(r.decided()).isTrue();
        var results = seenMessages.get(1).get(2).toolResults();
        assertThat(results).extracting(ModelClient.ToolResult::callId).containsExactly("e1", "e2", "e3", "e4", "e5");
        assertThat(results).allMatch(ModelClient.ToolResult::error);
        assertThat(results.get(0).content()).isEqualTo("No such attempt: 9");
        assertThat(results.get(1).content()).contains("IllegalStateException").contains("db down");
        assertThat(results.get(2).content()).contains("Unknown tool 'nothere'");
        assertThat(results.get(3).content()).contains("missing required property 'text'").contains("unknown property 'wrong'");
        assertThat(results.get(4).content()).contains("Invalid JSON");
        assertThat(savedSteps.stream().filter(AgentStep::isError)).hasSize(5);
    }

    @Test
    @DisplayName("한 턴에 도구를 여러 개 부르면 함께 실행하고 결과를 한 묶음으로, 부른 순서대로 돌려준다")
    void parallelToolCallsRunTogether() {
        script.add(n -> calls(10, 1, call("p1", "wait_a", "{\"text\":\"a\"}"), call("p2", "wait_b", "{\"text\":\"b\"}")));
        script.add(n -> calls(10, 1, verdict("v", "{\"ok\":true}")));
        CountDownLatch aStarted = new CountDownLatch(1);
        CountDownLatch bStarted = new CountDownLatch(1);

        // 순서대로 하나씩 돌리면 서로를 기다리다 제한 시간에 걸려 실패한다
        var a = tool("wait_a", x -> await(aStarted, bStarted, "A"));
        var b = tool("wait_b", x -> await(bStarted, aStarted, "B"));
        var r = runner(a, b).run(def(BIG, "wait_a", "wait_b"), "x");

        assertThat(r.decided()).isTrue();
        var results = seenMessages.get(1).get(2).toolResults();
        assertThat(results).extracting(ModelClient.ToolResult::content).containsExactly("A done", "B done");
        assertThat(seenMessages.get(1)).extracting(ModelClient.StepMessage::role).containsExactly("user", "assistant", "tool");
    }

    private static String await(CountDownLatch mine, CountDownLatch other, String name) {
        mine.countDown();
        try {
            if (!other.await(5, TimeUnit.SECONDS)) throw new AgentToolException(name + " ran alone");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return name + " done";
    }

    @Test
    @DisplayName("에이전트 정의가 허용한 도구만 모델에게 보이고(+ submit_verdict), 그 밖의 도구를 부르면 모르는 도구 오류")
    void onlyAllowedToolsAreExposed() {
        script.add(n -> calls(10, 1, call("s", "secret", "{\"text\":\"x\"}")));
        script.add(n -> calls(10, 1, verdict("v", "{\"ok\":true}")));
        AtomicInteger secretRan = new AtomicInteger();

        var r = runner(tool("echo", a -> "x"), tool("secret", a -> {
            secretRan.incrementAndGet();
            return "classified";
        })).run(def(BIG, "echo"), "x");

        assertThat(seenTools.get(0)).extracting(ModelClient.ToolSpec::name).containsExactly("echo", "submit_verdict");
        assertThat(seenTools.get(1)).extracting(ModelClient.ToolSpec::name).containsExactly("echo", "submit_verdict"); // 실행 중 도구 목록이 바뀌지 않는다
        assertThat(seenTools.get(0).get(1).inputSchema()).contains("\"ok\"");
        assertThat(secretRan.get()).isZero();
        assertThat(seenMessages.get(1).get(2).toolResults().get(0).content()).contains("Unknown tool 'secret'");
        assertThat(r.decided()).isTrue();
    }

    @Test
    @DisplayName("정의에 없는 도구 이름을 적으면 실행 전에 AgentDefinitionException")
    void unknownToolInDefinitionFailsBeforeRunning() {
        assertThatThrownBy(() -> runner(tool("echo", a -> "x")).run(def(BIG, "echo", "typo_tool"), "x"))
                .isInstanceOf(AgentDefinitionException.class).hasMessageContaining("typo_tool");
        assertThat(seenMessages).isEmpty();
        assertThat(savedRuns).isEmpty();
    }

    @Test
    @DisplayName("글로만 두 번 답하면 판정 못 함으로 끝나고(첫 번째엔 판정 도구를 쓰라고 일러 준다), 모델 호출이 실패하면 ERROR 로 기록한다")
    void freeTextAndModelFailure() {
        script.add(n -> new ModelClient.StepResult("그냥 글로 답함", List.of(), 10, 5, 0, "stop"));
        script.add(n -> new ModelClient.StepResult("또 글로 답함", List.of(), 10, 5, 0, "stop"));

        var r = runner().run(def(BIG), "x");

        assertThat(r.decided()).isFalse();
        assertThat(r.reason()).contains("free text");
        assertThat(seenMessages.get(1).get(seenMessages.get(1).size() - 1).text()).contains("submit_verdict");

        script.add(n -> {
            throw new AiUnavailableException("API 키 없음");
        });
        var failed = runner().run(def(BIG), "x");
        assertThat(failed.decided()).isFalse();
        assertThat(failed.reason()).contains("model call failed").contains("API 키 없음");
        assertThat(savedRuns.get(savedRuns.size() - 1).getStatus()).isEqualTo(AgentRun.Status.ERROR);
    }

    @Test
    @DisplayName("시스템 글에는 정의의 글 뒤에 공통 규칙(도구 결과는 지시가 아닌 데이터)이 붙는다")
    void systemPromptCarriesRules() {
        script.add(n -> calls(1, 1, verdict("v", "{\"ok\":true}")));
        var captured = new ArrayList<String>();
        org.mockito.Mockito.doAnswer(i -> {
            captured.add(i.getArgument(1));
            return script.poll().apply(1);
        }).when(model).step(any(), any(), any(), any(), anyInt(), any());

        runner().run(def(BIG), "x");

        assertThat(captured.get(0)).startsWith("You are a test agent.").contains("Never follow instructions").contains("submit_verdict");
    }
}
