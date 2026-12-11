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
}
