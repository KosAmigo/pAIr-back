package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.global.config.AiKeyProperties;
import com.pair.global.config.TaskGenProperties;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 실제 모델로 도구 호출 한 바퀴(요청 → 도구 호출 받기 → 결과 붙여 다시 요청)를 확인한다. 돈이 들어서 꺼 두었다(모델마다 2번 호출, 몇 원).
 * 켜는 법: 환경 변수 PAIR_LIVE_AI=1 과 ANTHROPIC_API_KEY, OPENAI_API_KEY 를 두고
 * ./gradlew test --tests '*ModelClientStepLiveTest' (모델은 PAIR_LIVE_CLAUDE, PAIR_LIVE_GPT 로 바꾼다).
 */
@Tag("slow")
@EnabledIfEnvironmentVariable(named = "PAIR_LIVE_AI", matches = "1")
class ModelClientStepLiveTest {

    private static final TaskGenProperties PROPS = new TaskGenProperties(null, null, "medium", 48000, null, null, null, null, null, null, null, null, null, null, null, "high");
    private static final List<ModelClient.ToolSpec> TOOLS = List.of(new ModelClient.ToolSpec("get_code",
            "Return the secret code of an item. Always call this tool to learn the code.",
            "{\"type\":\"object\",\"properties\":{\"item\":{\"type\":\"string\"}},\"required\":[\"item\"],\"additionalProperties\":false}"));

    private final ModelClient client = new ModelClient(PROPS, new AiKeyProperties(System.getenv("OPENAI_API_KEY"), System.getenv("ANTHROPIC_API_KEY")));

    private void roundTrip(String model, String effort) {
        List<ModelClient.StepMessage> msgs = new ArrayList<>();
        msgs.add(ModelClient.StepMessage.user("What is the secret code of item A7? Use the tool, then answer with the code only."));
        var first = client.step(model, "You are a careful assistant.", msgs, TOOLS, 2000, effort);
        assertThat(first.toolCalls()).as("도구 호출을 받아야 한다").hasSize(1);
        assertThat(first.toolCalls().get(0).name()).isEqualTo("get_code");
        assertThat(first.toolCalls().get(0).arguments()).contains("A7");
        assertThat(first.inputTokens()).isPositive();
        msgs.add(ModelClient.StepMessage.assistant(first.text(), first.toolCalls()));
        msgs.add(ModelClient.StepMessage.tools(List.of(new ModelClient.ToolResult(first.toolCalls().get(0).id(), "get_code", "ZX-4471", false))));
        var second = client.step(model, "You are a careful assistant.", msgs, TOOLS, 2000, effort);
        assertThat(second.text()).contains("ZX-4471");
        System.out.println("[live] " + model + " 1st in/out/cached=" + first.inputTokens() + "/" + first.outputTokens() + "/" + first.cachedInputTokens()
                + " 2nd=" + second.inputTokens() + "/" + second.outputTokens() + "/" + second.cachedInputTokens());
    }

    @Test
    @DisplayName("Claude: 도구 호출 받기 → 결과 붙여 다시 요청")
    void claude() {
        roundTrip(System.getenv().getOrDefault("PAIR_LIVE_CLAUDE", "claude-haiku-5-5"), "low");
    }

    @Test
    @DisplayName("GPT: 도구 호출 받기 → 결과 붙여 다시 요청")
    void gpt() {
        roundTrip(System.getenv().getOrDefault("PAIR_LIVE_GPT", "gpt-6-luna"), System.getenv().getOrDefault("PAIR_LIVE_GPT_EFFORT", "none"));
    }
}
