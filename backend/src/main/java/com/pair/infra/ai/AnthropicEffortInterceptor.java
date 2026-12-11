package com.pair.infra.ai;

import java.io.IOException;

import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.lang.NonNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

    AnthropicEffortInterceptor(String effort) {
        this.effort = effort;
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
        byte[] next = JSON.writeValueAsBytes(obj);
        request.getHeaders().setContentLength(next.length);
        return execution.execute(request, next);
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
