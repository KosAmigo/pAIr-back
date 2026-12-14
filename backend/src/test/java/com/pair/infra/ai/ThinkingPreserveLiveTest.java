package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.pair.global.config.AiKeyProperties;
import com.pair.global.config.TaskGenProperties;

/**
 * 실제 Claude 로 도구 호출이 2번 이어지는 대화를 하고, 생각 블록을 버릴 때(현재)와 보존할 때를 나눠 본다. 돈이 들어서 꺼 두었다.
 * 켜는 법: PAIR_LIVE_AI=1, ANTHROPIC_API_KEY 를 두고 ./gradlew test --tests '*ThinkingPreserveLiveTest'
 * (횟수 PAIR_LIVE_N 기본 10, 모델 PAIR_LIVE_CLAUDE 기본 claude-sonnet-5-5, 강도 PAIR_LIVE_EFFORT 기본 medium)
 */
@Tag("slow")
@EnabledIfEnvironmentVariable(named = "PAIR_LIVE_AI", matches = "1")
class ThinkingPreserveLiveTest {

    private static final TaskGenProperties PROPS = new TaskGenProperties(null, null, "medium", 48000, null, null, null, null, null, null, null, null, null, "high");
    private static final List<ModelClient.ToolSpec> TOOLS = List.of(new ModelClient.ToolSpec("get_code",
            "Return the secret code of an item. Always call this tool to learn a code.",
            "{\"type\":\"object\",\"properties\":{\"item\":{\"type\":\"string\"}},\"required\":[\"item\"],\"additionalProperties\":false}"));

    private static final String TASK = "Item A7 has a code. That code is also the name of a second item. Use get_code on A7, then get_code on the item named by that code, then take the number in the second code, multiply it by 37, add 11, and answer with the final number only.";

    private record Outcome(boolean ok, String error, int turns, long in, long out, long cached, boolean sawRaw) {}

    private Outcome run(ModelClient client, String model, String effort) {
        List<ModelClient.StepMessage> msgs = new ArrayList<>();
        msgs.add(ModelClient.StepMessage.user(TASK));
        long in = 0;
        long out = 0;
        long cached = 0;
        boolean sawRaw = false;
        try {
            for (int turn = 1; turn <= 6; turn++) {
                var r = client.step(model, "You are a careful assistant.", msgs, TOOLS, 4000, effort);
                in += r.inputTokens();
                out += r.outputTokens();
                cached += r.cachedInputTokens();
                sawRaw |= r.raw() != null;
                if (r.toolCalls().isEmpty()) return new Outcome(r.text().contains("344"), r.text().contains("344") ? "" : "wrong answer: " + r.text(), turn, in, out, cached, sawRaw);
                msgs.add(ModelClient.StepMessage.assistant(r));
                List<ModelClient.ToolResult> results = new ArrayList<>();
                for (var c : r.toolCalls()) {
                    String code = c.arguments().contains("A7") ? "ZED-A1" : c.arguments().contains("ZED-A1") ? "ZED-9" : "unknown item";
                    results.add(new ModelClient.ToolResult(c.id(), c.name(), code, false));
                }
                msgs.add(ModelClient.StepMessage.tools(results));
            }
            return new Outcome(false, "too many turns", 6, in, out, cached, sawRaw);
        } catch (RuntimeException e) {
            return new Outcome(false, String.valueOf(e.getMessage()), 0, in, out, cached, sawRaw);
        }
    }

    private void measure(boolean keep) {
        measure(keep, false);
    }

    private void measure(boolean keep, boolean request) {
        String model = System.getenv().getOrDefault("PAIR_LIVE_CLAUDE", "claude-sonnet-5-5");
        String effort = System.getenv().getOrDefault("PAIR_LIVE_EFFORT", "medium");
        int n = Integer.parseInt(System.getenv().getOrDefault("PAIR_LIVE_N", "10"));
        var client = new ModelClient(PROPS, new AiKeyProperties("", System.getenv("ANTHROPIC_API_KEY")), keep, request);
        int bad = 0;
        int http400 = 0;
        long in = 0;
        long out = 0;
        long cached = 0;
        for (int i = 1; i <= n; i++) {
            Outcome o = run(client, model, effort);
            if (!o.ok()) bad++;
            if (o.error().contains("400")) http400++;
            in += o.in();
            out += o.out();
            cached += o.cached();
            System.out.println("[thinking-live] keep=" + keep + " run=" + i + " ok=" + o.ok() + " turns=" + o.turns() + " in/out/cached=" + o.in() + "/" + o.out() + "/" + o.cached()
                    + " raw=" + o.sawRaw() + (o.ok() ? "" : " error=" + o.error().replace('\n', ' ')));
        }
        System.out.println("[thinking-live] keep=" + keep + " SUMMARY n=" + n + " failed=" + bad + " http400=" + http400 + " in/out/cached=" + in + "/" + out + "/" + cached);
        assertThat(n).isPositive();
    }

    @Test
    @DisplayName("현재(생각 블록 버림): 도구 호출 2번 대화를 N번")
    void dropped() {
        measure(false);
    }

    @Test
    @DisplayName("보존: 같은 대화를 N번")
    void preserved() {
        measure(true);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PAIR_LIVE_REQUEST", matches = "1")
    @DisplayName("thinking 요청 + 보존")
    void requestedAndPreserved() {
        measure(true, true);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PAIR_LIVE_REQUEST", matches = "1")
    @DisplayName("thinking 요청 + 버림(400 이 나는지)")
    void requestedAndDropped() {
        measure(false, true);
    }
}
