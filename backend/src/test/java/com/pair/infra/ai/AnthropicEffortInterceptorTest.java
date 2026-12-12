package com.pair.infra.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.http.HttpStatus;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class AnthropicEffortInterceptorTest {

    @Test
    void addsEffortAndMovesOutputFormat() throws Exception {
        var req = new MockClientHttpRequest(HttpMethod.POST, URI.create("https://api.anthropic.com/v1/messages"));
        String body = "{\"model\":\"claude-haiku-5-5\",\"max_tokens\":100,\"output_format\":{\"type\":\"json_schema\",\"schema\":{}}}";
        AtomicReference<byte[]> sent = new AtomicReference<>();
        try (var res = new AnthropicEffortInterceptor("medium").intercept(req, body.getBytes(StandardCharsets.UTF_8), (r, b) -> {
            sent.set(b);
            return new MockClientHttpResponse(new byte[0], HttpStatus.OK);
        })) {
            assertEquals(HttpStatus.OK, res.getStatusCode());
        }
        JsonNode out = new ObjectMapper().readTree(sent.get());
        assertEquals("medium", out.path("output_config").path("effort").asText());
        assertEquals("json_schema", out.path("output_config").path("format").path("type").asText());
        assertFalse(out.has("output_format"));
        assertEquals(sent.get().length, req.getHeaders().getContentLength());
    }

    private JsonNode send(String body) throws Exception {
        var req = new MockClientHttpRequest(HttpMethod.POST, URI.create("https://api.anthropic.com/v1/messages"));
        AtomicReference<byte[]> sent = new AtomicReference<>();
        try (var res = new AnthropicEffortInterceptor("medium").intercept(req, body.getBytes(StandardCharsets.UTF_8), (r, b) -> {
            sent.set(b);
            return new MockClientHttpResponse(new byte[0], HttpStatus.OK);
        })) {
            assertEquals(HttpStatus.OK, res.getStatusCode());
        }
        return new ObjectMapper().readTree(sent.get());
    }

    @Test
    void addsAutoCacheWhenToolsPresent() throws Exception {
        JsonNode out = send("{\"model\":\"m\",\"tools\":[{\"name\":\"t\"}]}");
        assertEquals("ephemeral", out.path("cache_control").path("type").asText());
    }

    @Test
    void noAutoCacheWithoutTools() throws Exception {
        assertFalse(send("{\"model\":\"m\"}").has("cache_control"));
    }

    @Test
    void strictMarkBecomesStrictFieldOnTool() throws Exception {
        JsonNode out = send("{\"model\":\"m\",\"tools\":[{\"name\":\"submit_verdict\",\"input_schema\":{\"type\":\"object\",\"x-pair-strict\":true}},{\"name\":\"other\",\"input_schema\":{\"type\":\"object\"}}]}");
        JsonNode verdict = out.path("tools").get(0);
        assertEquals(true, verdict.path("strict").asBoolean());
        assertFalse(verdict.path("input_schema").has("x-pair-strict"));
        assertFalse(out.path("tools").get(1).has("strict"));
    }

    @Test
    void noAutoCacheWithEmptyTools() throws Exception {
        assertFalse(send("{\"model\":\"m\",\"tools\":[]}").has("cache_control"));
    }

    @Test
    void keepsExistingTopLevelCacheControl() throws Exception {
        JsonNode out = send("{\"model\":\"m\",\"tools\":[{\"name\":\"t\"}],\"cache_control\":{\"type\":\"ephemeral\",\"ttl\":\"1h\"}}");
        assertEquals("1h", out.path("cache_control").path("ttl").asText());
    }

    @Test
    void leavesOtherPathsAlone() throws Exception {
        var req = new MockClientHttpRequest(HttpMethod.POST, URI.create("https://api.anthropic.com/v1/models"));
        byte[] body = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
        AtomicReference<byte[]> sent = new AtomicReference<>();
        try (var res = new AnthropicEffortInterceptor("low").intercept(req, body, (r, b) -> {
            sent.set(b);
            return new MockClientHttpResponse(new byte[0], HttpStatus.OK);
        })) {
            assertEquals(HttpStatus.OK, res.getStatusCode());
        }
        assertEquals("{\"a\":1}", new String(sent.get(), StandardCharsets.UTF_8));
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String THINKING = "{\"type\":\"thinking\",\"thinking\":\"먼저 읽자\",\"signature\":\"sig-1\"}";
    private static final String REDACTED = "{\"type\":\"redacted_thinking\",\"data\":\"enc-2\"}";

    /** 응답을 돌려주는 가짜 서버로 요청 하나를 보내고, 서버가 받은 요청과 호출자가 읽은 응답 본문을 돌려준다 */
    private static String[] exchange(String requestBody, String responseBody) throws Exception {
        var req = new MockClientHttpRequest(HttpMethod.POST, URI.create("https://api.anthropic.com/v1/messages"));
        AtomicReference<byte[]> sent = new AtomicReference<>();
        try (var res = new AnthropicEffortInterceptor("medium").intercept(req, requestBody.getBytes(StandardCharsets.UTF_8), (r, b) -> {
            sent.set(b);
            return new MockClientHttpResponse(responseBody.getBytes(StandardCharsets.UTF_8), HttpStatus.OK);
        })) {
            return new String[] {new String(sent.get(), StandardCharsets.UTF_8), new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8)};
        }
    }

    @Test
    void relayCapturesThinkingBlocksAndPutsThemFirstInTheNextRequest() throws Exception {
        String response = "{\"content\":[" + THINKING + "," + REDACTED + ",{\"type\":\"text\",\"text\":\"읽겠다\"},{\"type\":\"tool_use\",\"id\":\"t1\",\"name\":\"x\",\"input\":{}}]}";
        var first = ThinkingRelay.open(java.util.List.of());
        String[] out1;
        try {
            out1 = exchange("{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", response);
        } finally {
            ThinkingRelay.close();
        }
        assertEquals(response, out1[1]); // 호출자는 응답을 그대로 읽는다
        String raw = first.captured();
        assertEquals(MAPPER.readTree("[" + THINKING + "," + REDACTED + "]"), MAPPER.readTree(raw)); // 글과 도구 호출은 담지 않는다

        ThinkingRelay.open(java.util.List.of(raw));
        String[] out2;
        try {
            out2 = exchange("{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"},{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"읽겠다\"},"
                    + "{\"type\":\"tool_use\",\"id\":\"t1\",\"name\":\"x\",\"input\":{}}]},{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"t1\",\"content\":\"ok\"}]}]}", response);
        } finally {
            ThinkingRelay.close();
        }
        JsonNode assistant = MAPPER.readTree(out2[0]).path("messages").get(1).path("content");
        assertEquals(4, assistant.size());
        assertEquals(MAPPER.readTree(THINKING), assistant.get(0)); // 원본 그대로, 같은 순서, 맨 앞
        assertEquals(MAPPER.readTree(REDACTED), assistant.get(1));
        assertEquals("text", assistant.get(2).path("type").asText());
        assertEquals("tool_use", assistant.get(3).path("type").asText());
    }

    @Test
    void relayMatchesThinkingToAssistantMessagesByOrderAndSkipsTurnsWithoutBlocks() throws Exception {
        ThinkingRelay.open(java.util.Arrays.asList(null, "[" + REDACTED + "]"));
        String[] out;
        try {
            out = exchange("{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"},{\"role\":\"assistant\",\"content\":\"첫째\"},{\"role\":\"user\",\"content\":\"next\"},"
                    + "{\"role\":\"assistant\",\"content\":\"둘째\"}]}", "{\"content\":[{\"type\":\"text\",\"text\":\"끝\"}]}");
        } finally {
            ThinkingRelay.close();
        }
        JsonNode messages = MAPPER.readTree(out[0]).path("messages");
        assertEquals("첫째", messages.get(1).path("content").asText()); // 생각 블록이 없던 턴은 그대로
        JsonNode second = messages.get(3).path("content");
        assertEquals("redacted_thinking", second.get(0).path("type").asText());
        assertEquals("둘째", second.get(1).path("text").asText()); // 글만 있던 content 는 text 블록으로 바꿔 뒤에 둔다
    }

    @Test
    void withoutRelayRequestAndResponseAreUntouched() throws Exception {
        String request = "{\"model\":\"m\",\"messages\":[{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"a\"}]}]}";
        String[] out = exchange(request, "{\"content\":[" + THINKING + "]}");
        assertFalse(out[0].contains("signature"));
        assertEquals("{\"content\":[" + THINKING + "]}", out[1]);
    }

    @Test
    void relayLeavesUnreadableResponseBodyAlone() throws Exception {
        var relay = ThinkingRelay.open(java.util.List.of());
        try {
            String[] out = exchange("{\"model\":\"m\"}", "not json");
            assertEquals("not json", out[1]);
        } finally {
            ThinkingRelay.close();
        }
        assertEquals(null, relay.captured());
    }
}
