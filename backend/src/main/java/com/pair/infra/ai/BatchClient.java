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
 * Spring AI 1.1 / 2.x 모두 배치 API 를 지원하지 않아(2026-11-12 확인: OpenAI PR #5875, Anthropic PR #6713 미반영)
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

    public record Req(String customId, ObjectNode body) {}

    /**
     * 배치 상태. done: 끝났는지(성공, 실패, 만료, 취소 모두).
     * label: 사람이 읽는 상태(완료, 처리 중 등), finished/total: 끝난 요청 수 / 전체 요청 수
     */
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

    // ── 요청 만들기 (일반 채점과 같은 내용) ─────────────

    /** Claude 채점 요청 (ModelJudge(Claude)와 같음: 시스템 프롬프트 캐시, 구조화 출력, effort). */
    public ObjectNode claudeJudgeParams(String system, String prefix, String user, String schemaJson) {
        PairProperties.Model cfg = props.judge().claude();
        ObjectNode p = json.createObjectNode();
        p.put("model", cfg.model());
        p.put("max_tokens", cfg.maxTokens());
        cachedSystem(p, prefix == null || prefix.isBlank() ? system : system + "\n\n" + prefix);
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

    /** OpenAI 채점 요청 (ModelJudge(OpenAI)와 같음: Chat Completions, 구조화 출력, reasoning_effort). */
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

    /** OpenAI Chat Completions 공통 옵션: 출력 한도, reasoning_effort, 구조화 출력(JSON Schema 엄격). */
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

    // ── 과제 생성 요청 (ModelClient 바로 호출과 같은 내용) ─────────────

    /**
     * 구조화 출력(type 의 JSON Schema) 호출 하나의 배치 요청. ModelClient 의 바로 호출과 같은 스키마(BeanOutputConverter)·옵션을 쓴다.
     * Anthropic 은 스키마가 작으면 엄격 모드(output_config.format), 크면 스키마를 system 안내 글로만 준다(ModelClient 와 같은 기준).
     * 모델 이름이 claude-* 면 Anthropic, gpt-* 면 OpenAI 요청 본문을 만든다.
     */
    public <T> Req generateReq(String customId, String model, String system, String user, Class<T> type, int maxTokens, String effort) {
        BeanOutputConverter<T> converter = new BeanOutputConverter<>(type);
        String schema = converter.getJsonSchema();
        if ("anthropic".equals(vendorOf(model))) {
            boolean strict = schema.length() <= ModelClient.AnthropicBackend.STRICT_MAX_SCHEMA_CHARS;
            String sys = strict ? system : (system != null && !system.isBlank() ? system + "\n\n" : "") + converter.getFormat();
            ObjectNode p = json.createObjectNode();
            p.put("model", model);
            p.put("max_tokens", maxTokens);
            if (sys != null && !sys.isBlank()) cachedSystem(p, sys);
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
        return new Req(customId, b);
    }

    /** Anthropic 요청의 system 을 캐시 표시가 붙은 text 블록 하나로 넣는다 */
    private static void cachedSystem(ObjectNode params, String text) {
        ObjectNode block = params.putArray("system").addObject();
        block.put("type", "text");
        block.put("text", text);
        block.putObject("cache_control").put("type", "ephemeral");
    }

    /** 배치로 받은 글을 type 으로 읽는다(ModelClient 와 같은 변환). 못 읽으면 AiUnavailableException */
    @SuppressWarnings("ConstantValue") // convert 가 null 을 줄 수 있어 방어로 남긴다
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

    /** 모델 이름으로 고른 회사: anthropic 또는 openai (그 밖의 이름은 AiUnavailableException) */
    public static String vendorOf(String model) {
        return ModelClient.vendorOf(model);
    }

    // ── 회사 구분 없이 부르기(과제 생성 창구용. 테스트에서 이 메서드를 바꿔 끼운다) ─────────────

    /** 한 배치(한 회사)로 보내고 배치 id 를 돌려준다. OpenAI 는 한 배치에 한 모델만 넣을 수 있어 부르는 쪽이 모델별로 나눈다 */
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

    // ── Anthropic ─────────────────────

    private RestClient anthropic() {
        if (!keys.hasAnthropic()) throw new AiUnavailableException("Anthropic API 키가 없어 배치를 보낼 수 없습니다.");
        return RestClient.builder().baseUrl("https://api.anthropic.com")
                .defaultHeader("x-api-key", keys.anthropic())
                .defaultHeader("anthropic-version", ANTHROPIC_VERSION)
                .defaultHeader("anthropic-beta", ANTHROPIC_BETA)
                .build();
    }

    // ── 묶음 이름(group)으로 부르기: "claude" 또는 "openai:모델" (채점·재채점 배치용) ──

    /** 배치 묶음 이름. Claude 는 한 묶음, OpenAI 는 모델마다 한 묶음 */
    public static String groupOf(String kind, String model) {
        return "claude".equals(kind) ? "claude" : "openai:" + model;
    }

    // 아래는 client 를 첫 인자로 받는 정적 메서드다(테스트가 client 를 가짜로 바꿔도 anthropicXxx/openaiXxx 호출이 그대로 간다).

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

    /** 끝난 배치의 결과를 known 에 모은다. */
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

    /**
     * 배치 결과 파일(JSONL)은 UTF-8 로 읽는다. body(String.class) 는 응답에 charset 이 없으면 ISO-8859-1 로 읽어
     * 한글이 깨졌다(2026-11-28 g22: Sonnet 검수의 인용 문장이 깨져 자료 대조 거르기가 안 맞음)
     */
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

    // ── OpenAI ─────────────────────

    private RestClient openai() {
        if (!keys.hasOpenai()) throw new AiUnavailableException("OpenAI API 키가 없어 배치를 보낼 수 없습니다.");
        return RestClient.builder().baseUrl("https://api.openai.com")
                .defaultHeader("Authorization", "Bearer " + keys.openai())
                .build();
    }

    /** 한 배치에는 한 모델의 요청만 넣을 수 있다(OpenAI 규칙). 부르는 쪽이 모델별로 나눠서 부른다. */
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

    // ── 결과 읽기 ─────────────────────

    /** 배치 결과 하나에서 꺼낸 답. ok=false 면 error 에 이유. */
    public record Answer(boolean ok, String text, long inputTokens, long outputTokens, long cachedInputTokens, String finishReason, String error) {}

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
        return new Answer(true, text, u.path("input_tokens").asLong() + read + write, u.path("output_tokens").asLong(), read,
                msg.path("stop_reason").asText("none"), null);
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
        return new Answer(true, choice.path("message").path("content").asText(""), u.path("prompt_tokens").asLong(),
                u.path("completion_tokens").asLong(), u.path("prompt_tokens_details").path("cached_tokens").asLong(),
                choice.path("finish_reason").asText("none"), null);
    }

    // ── 내부 ───────────────────────────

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
