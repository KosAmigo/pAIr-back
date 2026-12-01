package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** OpenAI Responses API(도구 + 추론): 요청 만들기와 응답 읽기. 추론 항목은 raw 로 받아 다음 요청에 그대로 되돌려 보낸다(네트워크 없음) */
class ModelClientResponsesTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final ModelClient.ResponsesApi api = new ModelClient.ResponsesApi("http://localhost:0/none");
    private static final List<ModelClient.ToolSpec> TOOLS = List.of(new ModelClient.ToolSpec("get_code", "d",
            "{\"type\":\"object\",\"properties\":{\"item\":{\"type\":\"string\"}},\"required\":[\"item\"],\"additionalProperties\":false}"));

    private static final String RESPONSE = """
            {"status":"completed","output":[
              {"type":"reasoning","id":"rs_1","encrypted_content":"ENC","summary":[]},
              {"type":"function_call","id":"fc_1","call_id":"call_1","name":"get_code","arguments":"{\\"item\\":\\"A7\\"}"}
            ],"usage":{"input_tokens":120,"output_tokens":30,"input_tokens_details":{"cached_tokens":64}}}
            """;

    @Test
    @DisplayName("응답에서 도구 호출·토큰·캐시 토큰을 읽고, 추론 항목을 포함한 출력 항목을 raw 로 돌려준다")
    void parsesToolCallAndRaw() throws Exception {
        var r = api.parse(RESPONSE, "gpt-6-luna");

        assertThat(r.toolCalls()).hasSize(1);
        assertThat(r.toolCalls().getFirst().id()).isEqualTo("call_1");
        assertThat(r.toolCalls().getFirst().name()).isEqualTo("get_code");
        assertThat(r.toolCalls().getFirst().arguments()).contains("A7");
        assertThat(r.inputTokens()).isEqualTo(120);
        assertThat(r.outputTokens()).isEqualTo(30);
        assertThat(r.cachedInputTokens()).isEqualTo(64);
        assertThat(r.finishReason()).isEqualTo("tool_calls");
        JsonNode raw = JSON.readTree(r.raw());
        assertThat(raw).hasSize(2);
        assertThat(raw.get(0).get("type").asText()).isEqualTo("reasoning");
    }

    @Test
    @DisplayName("다음 요청: 모델 답의 raw(추론 항목 포함)를 그대로 넣고, 도구 결과는 function_call_output 으로, 추론 강도·store=false·암호화 추론 포함을 보낸다")
    void requestEchoesRawAndSendsEffort() throws Exception {
        var first = api.parse(RESPONSE, "gpt-6-luna");
        var msgs = List.of(ModelClient.StepMessage.user("코드는?"), ModelClient.StepMessage.assistant(first),
                ModelClient.StepMessage.tools(List.of(new ModelClient.ToolResult("call_1", "get_code", "ZX-1", false),
                        new ModelClient.ToolResult("call_2", "get_code", "bad", true))));

        JsonNode req = JSON.readTree(api.request("gpt-6-luna", "sys", msgs, TOOLS, 2000, "low"));

        assertThat(req.get("model").asText()).isEqualTo("gpt-6-luna");
        assertThat(req.get("instructions").asText()).isEqualTo("sys");
        assertThat(req.get("reasoning").get("effort").asText()).isEqualTo("low");
        assertThat(req.get("store").asBoolean()).isFalse();
        assertThat(req.get("include").get(0).asText()).isEqualTo("reasoning.encrypted_content");
        assertThat(req.get("max_output_tokens").asInt()).isEqualTo(2000);
        assertThat(req.get("tools").get(0).get("name").asText()).isEqualTo("get_code");
        assertThat(req.get("tools").get(0).get("parameters").get("type").asText()).isEqualTo("object");
        JsonNode in = req.get("input");
        assertThat(in).hasSize(5); // user, reasoning, function_call, output, output
        assertThat(in.get(0).get("role").asText()).isEqualTo("user");
        assertThat(in.get(1).get("type").asText()).isEqualTo("reasoning");
        assertThat(in.get(1).get("encrypted_content").asText()).isEqualTo("ENC");
        assertThat(in.get(2).get("type").asText()).isEqualTo("function_call");
        assertThat(in.get(3).get("type").asText()).isEqualTo("function_call_output");
        assertThat(in.get(3).get("call_id").asText()).isEqualTo("call_1");
        assertThat(in.get(3).get("output").asText()).isEqualTo("ZX-1");
        assertThat(in.get(4).get("output").asText()).isEqualTo("ERROR: bad");
    }

    @Test
    @DisplayName("raw 가 없는 답(다른 회사에서 이어 온 대화)은 글과 도구 호출로 다시 만든다")
    void rebuildsWithoutRaw() throws Exception {
        var msgs = List.of(ModelClient.StepMessage.user("q"),
                ModelClient.StepMessage.assistant("생각", List.of(new ModelClient.ToolCall("c9", "get_code", "{\"item\":\"B\"}"))));

        JsonNode in = JSON.readTree(api.request("gpt-6-luna", "", msgs, TOOLS, 100, "medium")).get("input");

        assertThat(in).hasSize(3);
        assertThat(in.get(1).get("role").asText()).isEqualTo("assistant");
        assertThat(in.get(2).get("call_id").asText()).isEqualTo("c9");
    }

    @Test
    @DisplayName("글만 있는 답은 stop, 아무것도 없고 incomplete 면 출력 한도 예외, 거절은 예외")
    void textStopAndErrors() {
        var ok = api.parse("{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"ZX-1\"}]}],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}", "m");
        assertThat(ok.text()).isEqualTo("ZX-1");
        assertThat(ok.finishReason()).isEqualTo("stop");
        assertThat(ok.toolCalls()).isEmpty();

        assertThatThrownBy(() -> api.parse("{\"status\":\"incomplete\",\"output\":[{\"type\":\"reasoning\",\"id\":\"r\"}],\"usage\":{\"input_tokens\":5,\"output_tokens\":9}}", "m"))
                .isInstanceOf(OutputLimitException.class);
        assertThatThrownBy(() -> api.parse("{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"refusal\",\"refusal\":\"no\"}]}]}", "m"))
                .isInstanceOf(AiUnavailableException.class).hasMessageContaining("refusal");
    }
}
