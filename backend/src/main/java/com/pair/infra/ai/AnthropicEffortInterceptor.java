package com.pair.infra.ai;

import java.io.IOException;

import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.lang.NonNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Spring AI 1.1 Anthropic 요청에 추론 강도(output_config.effort)를 넣는다.
 * Spring AI 1.1 에는 effort 옵션이 없고, 2.x 는 Spring Boot 4 가 필요해서 Boot 3.5 에서는 이 방법으로 채운다.
 * 함께, Spring AI 1.1 이 보내는 예전 이름의 구조화 출력(output_format)을 현재 이름(output_config.format)으로 옮긴다.
 * 도구가 있는 요청(에이전트 루프)에는 최상위 자동 캐시(cache_control)를 켜서 늘어나는 대화를 캐시한다.
 * Spring AI CONVERSATION_HISTORY 는 도구 결과 뒤로 표시가 옮겨 가지 않아 쓰지 않는다.
 */
final class AnthropicEffortInterceptor implements ClientHttpRequestInterceptor {

    /** ModelClient 가 strict 를 원하는 도구의 스키마에 다는 임시 표시. 요청에서는 지운다 */
    static final String STRICT_MARK = "x-pair-strict";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final String effort;
    private final CacheTtlPolicy cacheTtl;

    AnthropicEffortInterceptor(String effort) {
        this(effort, CacheTtlPolicy.LEGACY);
    }

    AnthropicEffortInterceptor(String effort, CacheTtlPolicy cacheTtl) {
        this.effort = effort;
        this.cacheTtl = cacheTtl;
    }

    @Override
    @NonNull
    public ClientHttpResponse intercept(@NonNull HttpRequest request, @NonNull byte[] body, @NonNull ClientHttpRequestExecution execution) throws IOException {
        if (!request.getURI().getPath().endsWith("/v1/messages") || body.length == 0) return execution.execute(request, body);
        JsonNode root = JSON.readTree(body);
        if (!(root instanceof ObjectNode obj)) return execution.execute(request, body);
        ObjectNode outputConfig = obj.has("output_config") && obj.get("output_config").isObject()
                ? (ObjectNode) obj.get("output_config") : obj.putObject("output_config");
        JsonNode format = obj.remove("output_format");
        if (format != null && !format.isNull()) outputConfig.set("format", format);
        if (effort != null && !effort.isBlank()) outputConfig.put("effort", effort.toLowerCase());
        if (outputConfig.isEmpty()) obj.remove("output_config");
        JsonNode tools = obj.get("tools");
        if (tools != null && tools.isArray() && !tools.isEmpty() && !obj.has("cache_control")) {
            obj.putObject("cache_control").put("type", "ephemeral");
        }
        markStrictTools(tools);
        String scope = CacheScope.current();
        if (scope != null) applyCacheTtl(obj, cacheTtl.direct(scope)); // 이름표가 없는 호출은 요청을 그대로 둔다
        ThinkingRelay relay = ThinkingRelay.current();
        if (relay != null) {
            restoreThinking(obj, relay);
            if (relay.requestThinking() && !obj.has("thinking")) obj.putObject("thinking").put("type", "adaptive");
        }
        byte[] next = JSON.writeValueAsBytes(obj);
        request.getHeaders().setContentLength(next.length);
        ClientHttpResponse response = execution.execute(request, next);
        return relay == null ? response : captureThinking(response, relay);
    }

    /** 이전 턴에서 받은 생각 블록을 해당 assistant 메시지 content 맨 앞에 원본 그대로 끼운다(고치거나 순서를 바꾸면 API 가 거절한다) */
    private static void restoreThinking(ObjectNode root, ThinkingRelay relay) throws IOException {
        if (!(root.get("messages") instanceof ArrayNode messages)) return;
        int assistantIndex = 0;
        for (JsonNode message : messages) {
            if (!(message instanceof ObjectNode msg) || !"assistant".equals(msg.path("role").asText())) continue;
            String blocks = relay.outgoing(assistantIndex++);
            if (blocks == null || blocks.isBlank()) continue;
            JsonNode saved = JSON.readTree(blocks);
            if (!saved.isArray() || saved.isEmpty()) continue;
            ArrayNode merged = JSON.createArrayNode();
            merged.addAll((ArrayNode) saved);
            JsonNode content = msg.get("content");
            if (content instanceof ArrayNode arr) {
                merged.addAll(arr);
            } else if (content != null && content.isTextual() && !content.asText().isEmpty()) {
                merged.addObject().put("type", "text").put("text", content.asText());
            }
            msg.set("content", merged);
        }
    }

    /** 응답의 thinking, redacted_thinking 블록을 원본 그대로 relay 에 담는다. 응답 본문은 한 번 읽어 같은 내용으로 다시 내준다 */
    private static ClientHttpResponse captureThinking(ClientHttpResponse response, ThinkingRelay relay) throws IOException {
        byte[] body = response.getBody().readAllBytes();
        try {
            JsonNode content = JSON.readTree(body).path("content");
            ArrayNode blocks = JSON.createArrayNode();
            for (JsonNode block : content) {
                String type = block.path("type").asText();
                if ("thinking".equals(type) || "redacted_thinking".equals(type)) blocks.add(block);
            }
            relay.capture(blocks.isEmpty() ? null : JSON.writeValueAsString(blocks));
        } catch (IOException | RuntimeException e) {
            relay.capture(null); // 읽지 못하는 본문(오류 응답 등)은 Spring AI 가 처리하게 그대로 둔다
        }
        return new BufferedResponse(response, body);
    }

    private record BufferedResponse(ClientHttpResponse delegate, byte[] body) implements ClientHttpResponse {
        @Override
        @NonNull
        public org.springframework.http.HttpStatusCode getStatusCode() throws IOException {
            return delegate.getStatusCode();
        }

        @Override
        @NonNull
        public String getStatusText() throws IOException {
            return delegate.getStatusText();
        }

        @Override
        public void close() {
            delegate.close();
        }

        @Override
        @NonNull
        public java.io.InputStream getBody() {
            return new java.io.ByteArrayInputStream(body);
        }

        @Override
        @NonNull
        public org.springframework.http.HttpHeaders getHeaders() {
            return delegate.getHeaders();
        }
    }

    /**
     * 요청의 모든 cache_control 에 단계별 캐시 유지 시간을 적용한다: none 이면 표시를 모두 떼고, 1h 면 ttl 을 달고, 5m 이면 ttl 을 뺀다(기본이 5분).
     * 한 요청 안의 표시는 모두 같은 값이라 "긴 것이 짧은 것보다 앞" 규칙을 지킨다
     */
    static void applyCacheTtl(JsonNode node, String ttl) {
        if (node instanceof ObjectNode obj) {
            if (obj.path("cache_control") instanceof ObjectNode control) {
                if (CacheTtlPolicy.NONE.equals(ttl)) {
                    obj.remove("cache_control");
                } else if (CacheTtlPolicy.ONE_HOUR.equals(ttl)) {
                    control.put("ttl", CacheTtlPolicy.ONE_HOUR);
                } else {
                    control.remove("ttl");
                }
            }
            for (JsonNode child : obj) applyCacheTtl(child, ttl);
        } else if (node != null && node.isArray()) {
            for (JsonNode child : node) applyCacheTtl(child, ttl);
        }
    }

    /** 스키마 맨 위에 STRICT_MARK 가 달린 도구는 표시를 떼고 도구에 strict:true 를 넣는다(Anthropic 엄격한 도구 입력, 베타 헤더 없음) */
    private static void markStrictTools(JsonNode tools) {
        if (tools == null || !tools.isArray()) return;
        for (JsonNode t : tools) {
            if (t instanceof ObjectNode tool && tool.path("input_schema") instanceof ObjectNode schema && schema.path(STRICT_MARK).asBoolean(false)) {
                schema.remove(STRICT_MARK);
                tool.put("strict", true);
            }
        }
    }
}
