package com.pair.infra.ai;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.pair.global.config.AiKeyProperties;
import com.pair.global.config.PairProperties;

import org.springframework.ai.converter.BeanOutputConverter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 배치 API (비용 절반, 결과는 몇 분~최대 24시간 뒤). 채점 툴의 배치 채점에서만 쓴다.
 * Spring AI 1.1 / 2.x 모두 배치 API 를 지원하지 않아
 * Spring 의 RestClient 로 직접 부른다. 요청 내용은 일반 채점(Spring AI)이 보내는 것과 같게 만든다.
 * - Anthropic: POST /v1/messages/batches → GET /v1/messages/batches/{id} → results_url (JSONL)
 * - OpenAI: POST /v1/files (purpose=batch, JSONL) → POST /v1/batches → GET /v1/batches/{id} → GET /v1/files/{output_file_id}/content
 */
@Component
@RequiredArgsConstructor
public class BatchClient {

    /** Spring AI 1.1 이 Anthropic 에 보내는 값과 같게 맞춘다 (AnthropicApi.DEFAULT_ANTHROPIC_VERSION, 구조화 출력 베타). */
    static final String ANTHROPIC_VERSION = "2023-06-01";
    static final String ANTHROPIC_BETA = "structured-outputs-2025-11-13";

    private final AiKeyProperties keys;
    private final PairProperties props;
    private final ObjectMapper json;

    static final String ONE_HOUR = "1h";
    /** Anthropic 배치 요청의 캐시 유지 시간: 1h 또는 5m(pair.ai.batch-cache-ttl, 기본 1h). 직접 만든 객체(테스트)는 5m */
    @org.springframework.beans.factory.annotation.Value("${pair.ai.batch-cache-ttl:1h}")
    private String cacheTtl = "5m";

    /** 단계별 캐시 유지 시간(pair.ai.cache-ttl.*). 단계 설정이 없으면 위의 전역값을 쓴다 */
    private CacheTtlPolicy cacheTtlPolicy = CacheTtlPolicy.LEGACY;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void useCacheTtlPolicy(CacheTtlPolicy policy) {
        this.cacheTtlPolicy = policy;
    }

    /** 이 단계의 배치 요청에 붙일 캐시 유지 시간(none, 5m, 1h). stage 가 null 이면 전역값 */
    private String ttlOf(String stage) {
        return cacheTtlPolicy.batch(stage, cacheTtl);
    }

    public record Req(String customId, ObjectNode body) {}

    /** done: 성공, 실패, 만료, 취소 모두 끝난 것으로 본다. */
    public record Status(String raw, boolean done, String resultsUrl, String outputFileId, String errorFileId,
                         String label, int finished, int total) {}

    private static String label(String s) {
        return switch (s) {
            case "validating" -> "검증 중";
            case "in_progress" -> "처리 중";
            case "finalizing" -> "마무리 중";
            case "completed", "ended" -> "완료";
            case "failed" -> "실패";
            case "expired" -> "만료";
            case "cancelling", "canceling" -> "취소 중";
            case "cancelled" -> "취소됨";
            default -> s;
        };
    }

    public ObjectNode claudeJudgeParams(String system, String prefix, String user, String schemaJson) {
        PairProperties.Model cfg = props.judge().claude();
        ObjectNode p = json.createObjectNode();
        p.put("model", cfg.model());
        p.put("max_tokens", cfg.maxTokens());
        cachedSystem(p, prefix == null || prefix.isBlank() ? system : system + "\n\n" + prefix, ttlOf("judge"));
        ObjectNode msg = p.putArray("messages").addObject();
        msg.put("role", "user");
        ObjectNode content = msg.putArray("content").addObject();
        content.put("type", "text");
        content.put("text", user);
        ObjectNode oc = p.putObject("output_config");
        ObjectNode format = oc.putObject("format");
        format.put("type", "json_schema");
        format.set("schema", parse(schemaJson));
        if (cfg.effort() != null && !cfg.effort().isBlank()) oc.put("effort", cfg.effort().toLowerCase());
        return p;
    }

    public ObjectNode openaiJudgeBody(String system, String prefix, String user, String schemaJson) {
        PairProperties.Model cfg = props.judge().openai();
        ObjectNode b = json.createObjectNode();
        b.put("model", cfg.model());
        ArrayNode msgs = b.putArray("messages");
        msgs.addObject().put("role", "system").put("content", prefix == null || prefix.isBlank() ? system : system + "\n\n" + prefix);
        msgs.addObject().put("role", "user").put("content", user);
        putOpenAiOptions(b, cfg.maxTokens(), cfg.effort(), schemaJson);
        return b;
    }

    private void putOpenAiOptions(ObjectNode b, long maxTokens, String effort, String schemaJson) {
        b.put("max_completion_tokens", maxTokens);
        if (effort != null && !effort.isBlank()) b.put("reasoning_effort", effort);
        ObjectNode rf = b.putObject("response_format");
        rf.put("type", "json_schema");
        ObjectNode js = rf.putObject("json_schema");
        js.put("name", "custom_schema");
        js.set("schema", parse(schemaJson));
        js.put("strict", true);
    }

    /** ModelClient 의 바로 호출과 같은 스키마(BeanOutputConverter)·옵션을 쓴다. */
    public <T> Req generateReq(String customId, String model, String system, String user, Class<T> type, int maxTokens, String effort) {
        return generateReq(customId, model, system, user, type, maxTokens, effort, null);
    }

    /** cacheKey: OpenAI 요청의 prompt_cache_key(Anthropic 요청에는 넣지 않는다) */
    public <T> Req generateReq(String customId, String model, String system, String user, Class<T> type, int maxTokens, String effort, String cacheKey) {
        return generateReq(customId, model, system, user, type, maxTokens, effort, cacheKey, null);
    }

    /** stage: 생성 단계 이름(REVIEW 등). Anthropic 요청의 캐시 유지 시간을 pair.ai.cache-ttl.&lt;단계&gt; 로 고른다 */
    public <T> Req generateReq(String customId, String model, String system, String user, Class<T> type, int maxTokens, String effort, String cacheKey, String stage) {
        BeanOutputConverter<T> converter = new BeanOutputConverter<>(type);
        String schema = converter.getJsonSchema();
        if ("anthropic".equals(vendorOf(model))) {
            boolean strict = schema.length() <= ModelClient.AnthropicBackend.STRICT_MAX_SCHEMA_CHARS;
            String sys = strict ? system : (system != null && !system.isBlank() ? system + "\n\n" : "") + converter.getFormat();
            ObjectNode p = json.createObjectNode();
            p.put("model", model);
            p.put("max_tokens", maxTokens);
            if (sys != null && !sys.isBlank()) {
                if (ModelClient.CacheHint.OFF_KEY.equals(cacheKey)) p.put("system", sys); // 캐시 표시 없이(1회 호출은 캐시 쓰기 값만 더 든다)
                else cachedSystem(p, sys, ttlOf(stage));
            }
            ObjectNode msg = p.putArray("messages").addObject();
            msg.put("role", "user");
            msg.put("content", user);
            ObjectNode oc = p.putObject("output_config");
            if (strict) {
                ObjectNode format = oc.putObject("format");
                format.put("type", "json_schema");
                format.set("schema", parse(schema));
            }
            if (effort != null && !effort.isBlank() && !effort.equalsIgnoreCase("none")) oc.put("effort", effort.toLowerCase());
            if (oc.isEmpty()) p.remove("output_config");
            return new Req(customId, p);
        }
        ObjectNode b = json.createObjectNode();
        b.put("model", model);
        ArrayNode msgs = b.putArray("messages");
        if (system != null && !system.isBlank()) msgs.addObject().put("role", "system").put("content", system);
        msgs.addObject().put("role", "user").put("content", user);
        putOpenAiOptions(b, maxTokens, effort, schema);
        if (cacheKey != null && !cacheKey.isBlank() && !ModelClient.CacheHint.OFF_KEY.equals(cacheKey)) b.put("prompt_cache_key", cacheKey);
        return new Req(customId, b);
    }

    /** ttl: none 이면 캐시 표시 없이 글만 보낸다(앞부분이 한 번만 쓰이면 쓰기 할증만 든다) */
    private void cachedSystem(ObjectNode params, String text, String ttl) {
        if (CacheTtlPolicy.NONE.equals(ttl)) {
            params.put("system", text);
            return;
        }
        ObjectNode block = params.putArray("system").addObject();
        block.put("type", "text");
        block.put("text", text);
        ObjectNode control = block.putObject("cache_control");
        control.put("type", "ephemeral");
        // 배치는 처리 순서가 섞이고 몇 분씩 걸려 5분 캐시를 놓치기 쉽다. 1h 면 쓰기가 2배(5분은 1.25배)지만 읽을 기회가 늘어난다
        if (ONE_HOUR.equals(ttl)) control.put("ttl", ONE_HOUR);
    }

    @SuppressWarnings("ConstantValue")
    public static <T> T read(Class<T> type, String text) {
        try {
            T v = new BeanOutputConverter<>(type).convert(text);
            if (v == null) throw new AiUnavailableException("결과가 비어 있습니다.");
            return v;
        } catch (RuntimeException e) {
            if (e instanceof AiUnavailableException a) throw a;
            throw new AiUnavailableException("결과를 읽지 못했습니다: " + e.getMessage());
        }
    }

    public static String vendorOf(String model) {
        return ModelClient.vendorOf(model);
    }

    /** OpenAI 는 한 배치에 한 모델만 넣을 수 있어 부르는 쪽이 모델별로 나눈다 */
    public String create(String vendor, List<Req> reqs) {
        return "anthropic".equals(vendor) ? anthropicCreate(reqs) : openaiCreate(reqs);
    }

    public Status status(String vendor, String id) {
        return "anthropic".equals(vendor) ? anthropicStatus(id) : openaiStatus(id);
    }

    /** 끝난 배치의 custom_id → 답. 결과에 없는 요청은 빠져 있다 */
    public Map<String, Answer> answers(String vendor, Status st) {
        Map<String, Answer> out = new LinkedHashMap<>();
        if ("anthropic".equals(vendor)) {
            if (st.resultsUrl() == null) return out;
            anthropicResults(st.resultsUrl()).forEach((k, v) -> out.put(k, fromAnthropic(v)));
        } else {
            openaiResults(st).forEach((k, v) -> out.put(k, fromOpenai(v)));
        }
        return out;
    }

    public void cancel(String vendor, String id) {
        if ("anthropic".equals(vendor)) anthropicCancel(id);
        else openaiCancel(id);
    }

    private RestClient anthropic() {
        if (!keys.hasAnthropic()) throw new AiUnavailableException("Anthropic API 키가 없어 배치를 보낼 수 없습니다.");
        return SpringAi.rest(keys).baseUrl("https://api.anthropic.com")
                .defaultHeader("x-api-key", keys.anthropic())
                .defaultHeader("anthropic-version", ANTHROPIC_VERSION)
                .defaultHeader("anthropic-beta", ANTHROPIC_BETA)
                .build();
    }

    public static String groupOf(String kind, String model) {
        return "claude".equals(kind) ? "claude" : "openai:" + model;
    }

    public static String createGroup(BatchClient c, String group, List<Req> reqs) {
        return "claude".equals(group) ? c.anthropicCreate(reqs) : c.openaiCreate(reqs);
    }

    public static Status statusGroup(BatchClient c, String group, String id) {
        return "claude".equals(group) ? c.anthropicStatus(id) : c.openaiStatus(id);
    }

    public static void cancelGroup(BatchClient c, String group, String id) {
        if ("claude".equals(group)) c.anthropicCancel(id);
        else c.openaiCancel(id);
    }

    public static void collect(BatchClient c, String group, Status st, Map<String, Answer> known) {
        if ("claude".equals(group)) {
            if (st.resultsUrl() != null) c.anthropicResults(st.resultsUrl()).forEach((k, v) -> known.put(k, fromAnthropic(v)));
        } else {
            c.openaiResults(st).forEach((k, v) -> known.put(k, fromOpenai(v)));
        }
    }

    public String anthropicCreate(List<Req> reqs) {
        ObjectNode body = json.createObjectNode();
        ArrayNode arr = body.putArray("requests");
        for (Req r : reqs) {
            ObjectNode o = arr.addObject();
            o.put("custom_id", r.customId());
            o.set("params", r.body());
        }
        JsonNode res = call("Anthropic 배치 생성", () -> anthropic().post().uri("/v1/messages/batches")
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class));
        return res.path("id").asText();
    }

    public Status anthropicStatus(String id) {
        JsonNode r = call("Anthropic 배치 조회", () -> anthropic().get().uri("/v1/messages/batches/{id}", id).retrieve().body(JsonNode.class));
        String s = r.path("processing_status").asText();
        String url = r.path("results_url").isTextual() ? r.path("results_url").asText() : null;
        JsonNode c = r.path("request_counts");
        int finished = c.path("succeeded").asInt() + c.path("errored").asInt() + c.path("canceled").asInt() + c.path("expired").asInt();
        return new Status(s + " " + c, "ended".equals(s), url, null, null, label(s), finished, finished + c.path("processing").asInt());
    }

    /** 배치 결과 파일(JSONL)은 UTF-8 로 읽는다. body(String.class) 는 charset 이 없으면 ISO-8859-1 로 읽어 한글이 깨진다. */
    static String utf8(byte[] body) {
        return body == null ? "" : new String(body, StandardCharsets.UTF_8);
    }

    /** custom_id → result ({type: succeeded|errored|canceled|expired, message, error}) */
    public Map<String, JsonNode> anthropicResults(String resultsUrl) {
        String text = utf8(call("Anthropic 배치 결과", () -> anthropic().get().uri(resultsUrl).retrieve().body(byte[].class)));
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (String line : lines(text)) {
            JsonNode n = parse(line);
            out.put(n.path("custom_id").asText(), n.path("result"));
        }
        return out;
    }

    public void anthropicCancel(String id) {
        call("Anthropic 배치 취소", () -> anthropic().post().uri("/v1/messages/batches/{id}/cancel", id).retrieve().body(JsonNode.class));
    }

    private RestClient openai() {
        if (!keys.hasOpenai()) throw new AiUnavailableException("OpenAI API 키가 없어 배치를 보낼 수 없습니다.");
        return SpringAi.rest(keys).baseUrl("https://api.openai.com")
                .defaultHeader("Authorization", "Bearer " + keys.openai())
                .build();
    }

    public String openaiCreate(List<Req> reqs) {
        StringBuilder sb = new StringBuilder();
        for (Req r : reqs) {
            ObjectNode line = json.createObjectNode();
            line.put("custom_id", r.customId());
            line.put("method", "POST");
            line.put("url", "/v1/chat/completions");
            line.set("body", r.body());
            sb.append(line).append("\n");
        }
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("purpose", "batch");
        form.add("file", new ByteArrayResource(sb.toString().getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return "pair-batch.jsonl";
            }
        });
        JsonNode file = call("OpenAI 배치 파일 업로드", () -> openai().post().uri("/v1/files")
                .contentType(MediaType.MULTIPART_FORM_DATA).body(form).retrieve().body(JsonNode.class));
        ObjectNode body = json.createObjectNode();
        body.put("input_file_id", file.path("id").asText());
        body.put("endpoint", "/v1/chat/completions");
        body.put("completion_window", "24h");
        JsonNode batch = call("OpenAI 배치 생성", () -> openai().post().uri("/v1/batches")
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class));
        return batch.path("id").asText();
    }

    public Status openaiStatus(String id) {
        JsonNode r = call("OpenAI 배치 조회", () -> openai().get().uri("/v1/batches/{id}", id).retrieve().body(JsonNode.class));
        String s = r.path("status").asText();
        boolean done = List.of("completed", "failed", "expired", "cancelled").contains(s);
        JsonNode c = r.path("request_counts");
        return new Status(s + " " + c, done, null,
                r.path("output_file_id").isTextual() ? r.path("output_file_id").asText() : null,
                r.path("error_file_id").isTextual() ? r.path("error_file_id").asText() : null,
                label(s), c.path("completed").asInt() + c.path("failed").asInt(), c.path("total").asInt());
    }

    /** custom_id → 줄 전체 ({response: {status_code, body}, error}) */
    public Map<String, JsonNode> openaiResults(Status st) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (String fileId : new String[] {st.outputFileId(), st.errorFileId()}) {
            if (fileId == null || fileId.isBlank()) continue;
            String text = utf8(call("OpenAI 배치 결과", () -> openai().get().uri("/v1/files/{id}/content", fileId).retrieve().body(byte[].class)));
            for (String line : lines(text)) {
                JsonNode n = parse(line);
                out.put(n.path("custom_id").asText(), n);
            }
        }
        return out;
    }

    public void openaiCancel(String id) {
        call("OpenAI 배치 취소", () -> openai().post().uri("/v1/batches/{id}/cancel", id).retrieve().body(JsonNode.class));
    }

    /** 배치 결과 하나에서 꺼낸 답. ok=false 면 error 에 이유. */
    public record Answer(boolean ok, String text, long inputTokens, long outputTokens, long cachedInputTokens, long cacheWriteTokens, String finishReason, String error) {

        public Answer(boolean ok, String text, long inputTokens, long outputTokens, long cachedInputTokens, String finishReason, String error) {
            this(ok, text, inputTokens, outputTokens, cachedInputTokens, 0, finishReason, error);
        }
    }

    /** Anthropic 결과: 생각 블록 뒤에 오는 마지막 text 블록을 답으로 쓴다(일반 채점과 같음). */
    public static Answer fromAnthropic(JsonNode result) {
        if (result == null || !"succeeded".equals(result.path("type").asText())) {
            return new Answer(false, "", 0, 0, 0, "none", result == null ? "결과 없음" : result.path("type").asText() + " " + result.path("error"));
        }
        JsonNode msg = result.path("message");
        String text = "";
        for (JsonNode b : msg.path("content")) {
            if ("text".equals(b.path("type").asText()) && !b.path("text").asText().isBlank()) text = b.path("text").asText();
        }
        JsonNode u = msg.path("usage");
        long read = u.path("cache_read_input_tokens").asLong();
        long write = u.path("cache_creation_input_tokens").asLong();
        Answer a = new Answer(true, text, u.path("input_tokens").asLong() + read + write, u.path("output_tokens").asLong(), read, write,
                msg.path("stop_reason").asText("none"), null);
        AiMetrics.batchTokens("Claude 배치", msg.path("model").asText("unknown"), a, true); // 결과를 받을 때 한 번만 센다
        return a;
    }

    /** OpenAI 결과 줄: response.body 가 Chat Completions 응답과 같다. */
    public static Answer fromOpenai(JsonNode line) {
        if (line == null) return new Answer(false, "", 0, 0, 0, "none", "결과 없음");
        JsonNode resp = line.path("response");
        if (resp.path("status_code").asInt() != 200) {
            return new Answer(false, "", 0, 0, 0, "none", "status " + resp.path("status_code").asInt() + " " + line.path("error") + " " + resp.path("body").path("error"));
        }
        JsonNode body = resp.path("body");
        JsonNode choice = body.path("choices").path(0);
        JsonNode u = body.path("usage");
        Answer a = new Answer(true, choice.path("message").path("content").asText(""), u.path("prompt_tokens").asLong(),
                u.path("completion_tokens").asLong(), u.path("prompt_tokens_details").path("cached_tokens").asLong(),
                choice.path("finish_reason").asText("none"), null);
        AiMetrics.batchTokens("OpenAI 배치", body.path("model").asText("unknown"), a, false);
        return a;
    }

    private JsonNode parse(String s) {
        try {
            return json.readTree(s);
        } catch (Exception e) {
            throw new AiUnavailableException("JSON 을 읽지 못했습니다: " + e.getMessage());
        }
    }

    private static List<String> lines(String text) {
        if (text == null) return List.of();
        return text.lines().map(String::trim).filter(l -> !l.isEmpty()).toList();
    }

    private static <T> T call(String what, java.util.function.Supplier<T> f) {
        try {
            T v = f.get();
            if (v == null) throw new AiUnavailableException(what + ": 응답이 비어 있습니다.");
            return v;
        } catch (RestClientResponseException e) {
            String body = e.getResponseBodyAsString();
            if (SpringAi.creditExhausted(body)) throw new AiUnavailableException(what + " 실패: " + SpringAi.creditMessage(what.toLowerCase().contains("anthropic") ? "Anthropic" : "OpenAI"));
            throw new AiUnavailableException(what + " 실패 (" + e.getStatusCode().value() + "): " + (body.length() > 300 ? body.substring(0, 300) : body));
        }
    }
}
