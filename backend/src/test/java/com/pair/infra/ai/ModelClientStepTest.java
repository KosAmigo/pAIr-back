package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pair.global.config.AiKeyProperties;
import com.pair.global.config.TaskGenProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.lang.NonNull;

class ModelClientStepTest {

    private static final TaskGenProperties PROPS = new TaskGenProperties(null, null, "medium", 48000, null, null, null, null, null, null, null, null, null, "high");

    private static final List<ModelClient.ToolSpec> TOOLS = List.of(
            new ModelClient.ToolSpec("read_transcript", "Read chat turns.", "{\"type\":\"object\",\"properties\":{\"attemptId\":{\"type\":\"string\"}},\"required\":[\"attemptId\"],\"additionalProperties\":false}"),
            new ModelClient.ToolSpec("submit_verdict", "Finish.", "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}"));

    private static final List<ModelClient.StepMessage> HISTORY = List.of(
            ModelClient.StepMessage.user("판정해 줘"),
            ModelClient.StepMessage.assistant("먼저 대화를 읽겠다", List.of(new ModelClient.ToolCall("call_1", "read_transcript", "{\"attemptId\":\"7\"}"))),
            ModelClient.StepMessage.tools(List.of(
                    new ModelClient.ToolResult("call_1", "read_transcript", "T01 user: hi", false),
                    new ModelClient.ToolResult("call_2", "list_events", "no such attempt", true))));

    static class Capture implements ChatModel {
        Prompt prompt;
        ChatResponse response;

        @Override
        @NonNull
        public ChatResponse call(@NonNull Prompt prompt) {
            this.prompt = prompt;
            return response;
        }
    }

    private static ChatResponse response(List<Generation> gens, DefaultUsage usage) {
        return new ChatResponse(gens, ChatResponseMetadata.builder().usage(usage).build());
    }

    private static Generation gen(AssistantMessage m, String finish) {
        return new Generation(m, ChatGenerationMetadata.builder().finishReason(finish).build());
    }

    private static ModelClient client(ModelClient.Backend openai, ModelClient.Backend anthropic) {
        return new ModelClient(PROPS, openai, anthropic);
    }

    @Test
    @DisplayName("OpenAI: 도구 정의를 싣고 내부 실행을 끄며, 추론 강도·출력 한도·기본 온도 없음이 그대로 간다. 도구 호출은 실행하지 않고 돌려준다")
    void openAiReturnsToolCallsWithoutExecuting() {
        var chat = new Capture();
        chat.response = response(List.of(gen(AssistantMessage.builder().content("대화를 읽겠다")
                .toolCalls(List.of(new AssistantMessage.ToolCall("call_a", "function", "read_transcript", "{\"attemptId\":\"7\"}"),
                        new AssistantMessage.ToolCall("call_b", "function", "list_events", "{\"attemptId\":\"7\"}"))).build(), "tool_calls")),
                new DefaultUsage(100, 20, 120));
        var c = client(new ModelClient.OpenAiBackend(chat), null);

        var r = c.step("gpt-6.1-terra", "system", HISTORY, TOOLS, 4000, "none"); // 추론 강도가 있으면 Responses API 로 간다(ModelClientResponsesTest)

        assertThat(r.toolCalls()).extracting(ModelClient.ToolCall::id, ModelClient.ToolCall::name)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("call_a", "read_transcript"), org.assertj.core.groups.Tuple.tuple("call_b", "list_events"));
        assertThat(r.toolCalls().getFirst().arguments()).isEqualTo("{\"attemptId\":\"7\"}");
        assertThat(r.text()).isEqualTo("대화를 읽겠다");
        assertThat(r.inputTokens()).isEqualTo(100);
        assertThat(r.outputTokens()).isEqualTo(20);
        assertThat(r.finishReason()).isEqualTo("tool_calls");

        var o = (OpenAiChatOptions) Objects.requireNonNull(chat.prompt.getOptions());
        assertThat(o.getInternalToolExecutionEnabled()).isFalse();
        assertThat(o.getToolCallbacks()).extracting(t -> t.getToolDefinition().name()).containsExactly("read_transcript", "submit_verdict");
        assertThat(o.getToolCallbacks().getFirst().getToolDefinition().inputSchema()).contains("additionalProperties");
        assertThat(o.getReasoningEffort()).isEqualTo("none"); // 도구와 추론 강도는 함께 못 써서(실제 호출 확인) none 으로 고정
        assertThat(o.getMaxCompletionTokens()).isEqualTo(4000);
        assertThat(o.getTemperature()).isNull();
        assertThat(ToolCallingChatOptions.isInternalToolExecutionEnabled(o)).isFalse();
    }

    @Test
    @DisplayName("Anthropic 생각 보존을 켜면: 받은 생각 블록이 StepResult.raw 로 나오고, 다음 호출에 같은 값이 assistant 순서대로 실린다. 끄면 raw 는 null")
    void anthropicKeepThinkingRoundTripsRaw() {
        String blocks = "[{\"type\":\"thinking\",\"thinking\":\"t\",\"signature\":\"sig\"}]";
        var seenOutgoing = new java.util.ArrayList<String>();
        var chat = new Capture() {
            @Override
            @NonNull
            public ChatResponse call(@NonNull Prompt prompt) {
                var relay = Objects.requireNonNull(ThinkingRelay.current());
                seenOutgoing.add(relay.outgoing(0));
                relay.capture(blocks);
                return super.call(prompt);
            }
        };
        chat.response = response(List.of(gen(new AssistantMessage("답"), "end_turn")), new DefaultUsage(5, 1, 6));
        var keep = client(null, new ModelClient.AnthropicBackend(new AiKeyProperties("", "sk-test"), e -> chat, true));

        var first = keep.step("claude-sonnet-5-5", "system", HISTORY, TOOLS, 4000, "medium");
        assertThat(first.raw()).isEqualTo(blocks);
        assertThat(ThinkingRelay.current()).isNull(); // 호출이 끝나면 통로는 닫힌다

        var next = new java.util.ArrayList<>(HISTORY);
        next.set(1, new ModelClient.StepMessage("assistant", "먼저 대화를 읽겠다", HISTORY.get(1).toolCalls(), List.of(), blocks));
        keep.step("claude-sonnet-5-5", "system", next, TOOLS, 4000, "medium");
        assertThat(seenOutgoing).containsExactly(null, blocks);

        var off = client(null, new ModelClient.AnthropicBackend(new AiKeyProperties("", "sk-test"), e -> new Capture() {
            @Override
            @NonNull
            public ChatResponse call(@NonNull Prompt prompt) {
                assertThat(ThinkingRelay.current()).isNull();
                return chat.response;
            }
        }));
        assertThat(off.step("claude-sonnet-5-5", "system", HISTORY, TOOLS, 4000, "medium").raw()).isNull();
    }

    @Test
    @DisplayName("Anthropic: 생각 블록은 글에서 빼고, 글·도구 호출이 따로 온 응답을 합친다. 내부 실행 끔, 캐시 SYSTEM_AND_TOOLS")
    void anthropicReturnsToolCallsWithoutExecuting() {
        var chat = new Capture();
        var thinking = gen(AssistantMessage.builder().content("속으로 생각").properties(Map.of("signature", "sig")).build(), "tool_use");
        var text = gen(new AssistantMessage("대화를 읽겠다"), "tool_use");
        var calls = gen(AssistantMessage.builder().content("").properties(Map.of()).toolCalls(List.of(
                new AssistantMessage.ToolCall("toolu_1", "function", "read_transcript", "{\"attemptId\":\"7\"}"))).build(), "tool_use");
        chat.response = response(List.of(thinking, text, calls), new DefaultUsage(50, 10, 60));
        var anthropic = new ModelClient.AnthropicBackend(new AiKeyProperties("", "sk-test"), e -> chat);
        var c = client(null, anthropic);

        var r = c.step("claude-sonnet-5-5", "system", HISTORY, TOOLS, 4000, "medium");

        assertThat(r.text()).isEqualTo("대화를 읽겠다");
        assertThat(r.toolCalls()).hasSize(1);
        assertThat(r.toolCalls().getFirst().id()).isEqualTo("toolu_1");
        assertThat(r.finishReason()).isEqualTo("tool_use");

        var o = (AnthropicChatOptions) Objects.requireNonNull(chat.prompt.getOptions());
        assertThat(o.getInternalToolExecutionEnabled()).isFalse();
        assertThat(o.getToolCallbacks()).extracting(t -> t.getToolDefinition().name()).containsExactly("read_transcript", "submit_verdict");
        assertThat(o.getMaxTokens()).isEqualTo(4000);
        assertThat(o.getTemperature()).isNull();
        assertThat(o.getCacheOptions().getStrategy().name()).isEqualTo("SYSTEM_AND_TOOLS");
    }

    @Test
    @DisplayName("대화 변환: 모델 답의 도구 호출과 도구 결과(오류는 ERROR: 로 표시)가 같은 id 로 이어진다")
    void messagesCarryToolCallsAndResults() {
        var chat = new Capture();
        chat.response = response(List.of(gen(new AssistantMessage("끝"), "stop")), new DefaultUsage(1, 1, 2));
        client(new ModelClient.OpenAiBackend(chat), null).step("gpt-6.1-terra", "system", HISTORY, TOOLS, 100, null);

        List<Message> sent = chat.prompt.getInstructions();
        assertThat(sent).hasSize(4); // system, user, assistant(호출), tool 묶음
        var assistant = (AssistantMessage) sent.get(2);
        assertThat(assistant.getText()).isEqualTo("먼저 대화를 읽겠다");
        assertThat(assistant.getToolCalls()).extracting(AssistantMessage.ToolCall::id).containsExactly("call_1");
        var tool = (ToolResponseMessage) sent.get(3);
        assertThat(tool.getResponses()).extracting(ToolResponseMessage.ToolResponse::id).containsExactly("call_1", "call_2");
        assertThat(tool.getResponses().get(0).responseData()).isEqualTo("T01 user: hi");
        assertThat(tool.getResponses().get(1).responseData()).isEqualTo("ERROR: no such attempt");
        assertThat(((OpenAiChatOptions) Objects.requireNonNull(chat.prompt.getOptions())).getReasoningEffort()).isEqualTo("none");
    }

    @Test
    @DisplayName("모델 이름으로 회사를 고른다. 키가 없으면 안내 오류, 응답이 비면 오류, 한도에 걸려 비면 OutputLimitException")
    void routingAndErrors() {
        var openaiChat = new Capture();
        var anthropicChat = new Capture();
        openaiChat.response = response(List.of(gen(new AssistantMessage("o"), "stop")), new DefaultUsage(1, 1, 2));
        anthropicChat.response = response(List.of(gen(new AssistantMessage("a"), "end_turn")), new DefaultUsage(1, 1, 2));
        var c = client(new ModelClient.OpenAiBackend(openaiChat), new ModelClient.AnthropicBackend(new AiKeyProperties("", "k"), e -> anthropicChat));
        assertThat(c.step("gpt-6-luna", null, HISTORY, TOOLS, 100, null).text()).isEqualTo("o");
        assertThat(c.step("claude-haiku-5-5", null, HISTORY, TOOLS, 100, null).text()).isEqualTo("a");
        assertThatThrownBy(() -> c.step("gemini-2", null, HISTORY, TOOLS, 100, null)).isInstanceOf(AiUnavailableException.class);

        var real = new ModelClient(PROPS, new AiKeyProperties("", ""));
        assertThatThrownBy(() -> real.step("claude-sonnet-5-5", null, HISTORY, TOOLS, 100, null)).hasMessageContaining("Anthropic API 키");
        assertThatThrownBy(() -> real.step("gpt-6.1-terra", null, HISTORY, TOOLS, 100, null)).hasMessageContaining("OpenAI API 키");

        openaiChat.response = response(List.of(gen(new AssistantMessage(""), "length")), new DefaultUsage(5, 100, 105));
        assertThatThrownBy(() -> c.step("gpt-6-luna", null, HISTORY, TOOLS, 100, null)).isInstanceOf(OutputLimitException.class);
        openaiChat.response = response(List.of(gen(new AssistantMessage(""), "stop")), new DefaultUsage(5, 1, 6));
        assertThatThrownBy(() -> c.step("gpt-6-luna", null, HISTORY, TOOLS, 100, null)).isInstanceOf(AiUnavailableException.class);
    }

    @Test
    @DisplayName("strict 도구는 조건을 맞출 때만 스키마에 표시가 달리고, 못 맞추면 일반 도구로 남는다")
    void strictMarkOnlyWhenSchemaFits() {
        String ok = "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"q\":{\"type\":\"string\"}},\"required\":[\"q\"],\"additionalProperties\":false}}},\"required\":[\"a\"],\"additionalProperties\":false}";
        String ranged = "{\"type\":\"object\",\"properties\":{\"n\":{\"type\":\"integer\",\"minimum\":0}},\"required\":[\"n\"],\"additionalProperties\":false}";
        String open = "{\"type\":\"object\",\"properties\":{\"n\":{\"type\":\"string\"}},\"required\":[\"n\"]}";
        String lengthy = "{\"type\":\"object\",\"properties\":{\"s\":{\"type\":\"string\",\"maxLength\":20}},\"required\":[\"s\"],\"additionalProperties\":false}";
        var out = ModelClient.strictMarked(List.of(
                new ModelClient.ToolSpec("v", "d", ok, true),
                new ModelClient.ToolSpec("r", "d", ranged, true),
                new ModelClient.ToolSpec("o", "d", open, true),
                new ModelClient.ToolSpec("plain", "d", ok),
                new ModelClient.ToolSpec("l", "d", lengthy, true)));
        assertThat(out.get(0).inputSchema()).contains(AnthropicEffortInterceptor.STRICT_MARK);
        // minimum, maximum 은 받는 쪽이 다시 검사하므로 모델에게 가는 스키마에서만 빠지고, 그래도 엄격 도구로 간다
        assertThat(out.get(1).inputSchema()).contains(AnthropicEffortInterceptor.STRICT_MARK).doesNotContain("minimum");
        assertThat(out.get(2).inputSchema()).doesNotContain(AnthropicEffortInterceptor.STRICT_MARK);
        assertThat(out.get(3).inputSchema()).doesNotContain(AnthropicEffortInterceptor.STRICT_MARK);
        assertThat(out.get(4).inputSchema()).doesNotContain(AnthropicEffortInterceptor.STRICT_MARK).contains("maxLength");
    }

    @Test
    @DisplayName("도구 정의 껍데기는 실행하지 않는다(실수로 불리면 오류)")
    void schemaOnlyToolRefusesToRun() {
        var cb = ModelClient.toolCallbacks(TOOLS).getFirst();
        assertThatThrownBy(() -> cb.call("{}")).isInstanceOf(IllegalStateException.class);
        assertThat(new ArrayList<>(ModelClient.toolCallbacks(null))).isEmpty();
    }
}
