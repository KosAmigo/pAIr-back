package com.pair.infra.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.anthropic.api.AnthropicApi;
import org.springframework.ai.anthropic.api.AnthropicCacheOptions;
import org.springframework.ai.anthropic.api.AnthropicCacheStrategy;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import com.pair.domain.taskgen.service.TaskGenAiService;
import com.pair.domain.taskgen.service.TaskGenSolverService;
import com.pair.global.config.AiKeyProperties;
import com.pair.global.config.TaskGenProperties;

/**
 * 모델 이름이 claude-* 면 Anthropic, gpt-* 면 OpenAI, 그 밖은 오류. 호출하는 쪽은 회사를 몰라도 된다.
 * 과제 생성기와 풀이 검사가 쓰는 도메인 인터페이스(TaskGenAiService, TaskGenSolverService)도 구현해 테스트에서 가짜로 바꿔 끼운다.
 * 스트리밍·배치 호출은 모양이 달라 AssistantClient, BatchClient 가 맡는다.
 */
@Component
@Slf4j
public class ModelClient implements TaskGenAiService, TaskGenSolverService {

    /** cachedInputTokens: 입력 중 캐시에서 읽은 토큰, cacheWriteTokens: 입력 중 캐시에 쓴 토큰(둘 다 inputTokens 에 포함) */
    public record Result<T>(T value, long inputTokens, long outputTokens, long cachedInputTokens, long cacheWriteTokens, boolean effortLowered) {

        public Result(T value, long inputTokens, long outputTokens, long cachedInputTokens) {
            this(value, inputTokens, outputTokens, cachedInputTokens, 0, false);
        }

        public Result(T value, TokenUsage usage, boolean effortLowered) {
            this(value, usage.input(), usage.output(), usage.cachedInput(), usage.cacheWrite(), effortLowered);
        }

        public TokenUsage usage() {
            return new TokenUsage(inputTokens, outputTokens, cachedInputTokens, cacheWriteTokens);
        }
    }

    public record TextResult(String text, long inputTokens, long outputTokens, long cachedInputTokens, long cacheWriteTokens) {

        public TextResult(String text, TokenUsage usage) {
            this(text, usage.input(), usage.output(), usage.cachedInput(), usage.cacheWrite());
        }

        public TokenUsage usage() {
            return new TokenUsage(inputTokens, outputTokens, cachedInputTokens, cacheWriteTokens);
        }

        public TextResult(String text, long inputTokens, long outputTokens, long cachedInputTokens) {
            this(text, inputTokens, outputTokens, cachedInputTokens, 0);
        }
    }

    /** strict: Anthropic 에 엄격한 도구 입력(strict)을 요청한다. 스키마가 조건을 못 맞추면 조용히 끄고 일반 도구로 보낸다. OpenAI 는 무시한다 */
    public record ToolSpec(String name, String description, String inputSchema, boolean strict) {
        public ToolSpec(String name, String description, String inputSchema) {
            this(name, description, inputSchema, false);
        }
    }

    public record ToolCall(String id, String name, String arguments) {}

    /** 도구를 돌린 결과. error 면 모델에게 "실패"로 알린다 */
    public record ToolResult(String callId, String name, String content, boolean error) {}

    public record StepMessage(String role, String text, List<ToolCall> toolCalls, List<ToolResult> toolResults, String raw) {

        public StepMessage(String role, String text, List<ToolCall> toolCalls, List<ToolResult> toolResults) {
            this(role, text, toolCalls, toolResults, null);
        }

        public static StepMessage user(String text) {
            return new StepMessage("user", text, List.of(), List.of());
        }

        public static StepMessage assistant(String text, List<ToolCall> calls) {
            return new StepMessage("assistant", text == null ? "" : text, calls == null ? List.of() : calls, List.of());
        }

        /** 모델 답을 그대로 돌려보낸다. raw 는 StepResult.raw(추론 항목 등 회사가 다음 호출에 요구하는 불투명 값) */
        public static StepMessage assistant(StepResult r) {
            return new StepMessage("assistant", r.text() == null ? "" : r.text(), r.toolCalls(), List.of(), r.raw());
        }

        public static StepMessage tools(List<ToolResult> results) {
            return new StepMessage("tool", "", List.of(), results);
        }
    }

    public record StepResult(String text, List<ToolCall> toolCalls, long inputTokens, long outputTokens, long cachedInputTokens, long cacheWriteTokens,
            String finishReason, String raw) {

        public StepResult(String text, List<ToolCall> toolCalls, long inputTokens, long outputTokens, long cachedInputTokens, String finishReason) {
            this(text, toolCalls, inputTokens, outputTokens, cachedInputTokens, 0, finishReason, null);
        }

        public StepResult(String text, List<ToolCall> toolCalls, TokenUsage usage, String finishReason, String raw) {
            this(text, toolCalls, usage.input(), usage.output(), usage.cachedInput(), usage.cacheWrite(), finishReason, raw);
        }

        public TokenUsage usage() {
            return new TokenUsage(inputTokens, outputTokens, cachedInputTokens, cacheWriteTokens);
        }
    }

    /**
     * 프롬프트 캐시 힌트. key: OpenAI prompt_cache_key(같은 앞부분 요청을 같은 서버로 보낸다), off: Anthropic 캐시 표시를 달지 않는다(1회 호출).
     * 힌트가 없는(null) 호출은 지금까지와 같다.
     */
    public record CacheHint(String key, boolean off) {

        public static final CacheHint OFF = new CacheHint(null, true);

        /** 캐시 키 자리에 넣으면 OFF 로 읽히는 표시(키 글만 넘기는 길에서 Anthropic 캐시 표시를 끌 때) */
        public static final String OFF_KEY = "@cache-off";

        public static CacheHint key(String key) {
            if (OFF_KEY.equals(key)) return OFF;
            return has(key) ? new CacheHint(key, false) : null;
        }
    }

    interface Backend {
        <T> Result<T> json(String model, String system, String cachedPrefix, String user, Class<T> type, int maxTokens, String effort);

        default <T> Result<T> json(String model, String system, String cachedPrefix, String user, Class<T> type, int maxTokens, String effort, CacheHint hint) {
            return json(model, system, cachedPrefix, user, type, maxTokens, effort);
        }

        TextResult text(String model, String system, String user, int maxTokens, String effort);

        default StepResult step(String model, String system, List<StepMessage> messages, List<ToolSpec> tools, int maxTokens, String effort) {
            throw new UnsupportedOperationException("이 구현은 step 을 지원하지 않습니다");
        }
    }

    private static final int SOLVER_MAX_TOKENS = 16000;

    private final TaskGenProperties cfg;
    private final Backend openai;
    private final Backend anthropic;
    private final ProviderBulkhead openaiGate;
    private final ProviderBulkhead anthropicGate;

    /**
     * fake=true 면 실제 모델을 부르지 않고 latency(± jitter 비율)만큼 기다린 뒤 빈 결과를 돌려준다(부하 테스트 전용, loadtest/).
     * 운영에서는 켜지 않는다(기본 꺼짐).
     */
    @org.springframework.beans.factory.annotation.Autowired
    public ModelClient(TaskGenProperties cfg, AiKeyProperties keys,
                       @Value("${pair.ai.fake.enabled:false}") boolean fake,
                       @Value("${pair.ai.fake.latency:30s}") java.time.Duration fakeLatency,
                       @Value("${pair.ai.fake.jitter:0.3}") double fakeJitter,
                       @Value("${pair.ai-http.max-concurrent-calls:32}") int maxConcurrentCalls,
                       @Value("${pair.ai-http.bulkhead-wait-seconds:300}") int bulkheadWaitSeconds,
                       org.springframework.beans.factory.ObjectProvider<io.micrometer.observation.ObservationRegistry> observations,
                       org.springframework.beans.factory.ObjectProvider<CacheTtlPolicy> cacheTtl,
                       @Value("${pair.ai.keep-thinking:false}") boolean keepThinking,
                       @Value("${pair.ai.request-thinking:false}") boolean requestThinking) {
        this(cfg, fake ? new FakeBackend(fakeLatency, fakeJitter) : new OpenAiBackend(keys, observations.getIfAvailable(() -> io.micrometer.observation.ObservationRegistry.NOOP)),
                fake ? new FakeBackend(fakeLatency, fakeJitter) : new AnthropicBackend(keys, observations.getIfAvailable(() -> io.micrometer.observation.ObservationRegistry.NOOP),
                        cacheTtl.getIfAvailable(() -> CacheTtlPolicy.LEGACY), keepThinking, requestThinking),
                new ProviderBulkhead("OpenAI", maxConcurrentCalls, java.time.Duration.ofSeconds(bulkheadWaitSeconds)),
                new ProviderBulkhead("Anthropic", maxConcurrentCalls, java.time.Duration.ofSeconds(bulkheadWaitSeconds)));
        if (fake) log.warn("가짜 AI 모드입니다: 모델을 부르지 않고 {}초(±{}%) 기다린 뒤 빈 결과를 돌려줍니다. 부하 테스트 전용",
                fakeLatency.toSeconds(), Math.round(fakeJitter * 100));
    }

    /** 실제 모델을 부르는 기본 구성 */
    public ModelClient(TaskGenProperties cfg, AiKeyProperties keys) {
        this(cfg, new OpenAiBackend(keys), new AnthropicBackend(keys));
    }

    /** 실제 모델을 부르되 생각 블록 보존을 직접 정하는 구성(측정용) */
    public ModelClient(TaskGenProperties cfg, AiKeyProperties keys, boolean keepThinking) {
        this(cfg, keys, keepThinking, false);
    }

    /** requestThinking: 에이전트 루프 요청에 thinking(adaptive)을 넣는다(측정용) */
    public ModelClient(TaskGenProperties cfg, AiKeyProperties keys, boolean keepThinking, boolean requestThinking) {
        this(cfg, new OpenAiBackend(keys), new AnthropicBackend(keys, io.micrometer.observation.ObservationRegistry.NOOP, CacheTtlPolicy.LEGACY, keepThinking, requestThinking));
    }

    ModelClient(TaskGenProperties cfg, Backend openai, Backend anthropic) {
        this(cfg, openai, anthropic, ProviderBulkhead.UNLIMITED, ProviderBulkhead.UNLIMITED);
    }

    ModelClient(TaskGenProperties cfg, Backend openai, Backend anthropic, ProviderBulkhead openaiGate, ProviderBulkhead anthropicGate) {
        this.cfg = cfg;
        this.openai = openai;
        this.anthropic = anthropic;
        this.openaiGate = openaiGate;
        this.anthropicGate = anthropicGate;
    }

    /** effort 가 비면 추론 강도를 보내지 않는다 */
    public <T> Result<T> json(String model, String system, String user, Class<T> type, int maxTokens, String effort) {
        return json(model, system, null, user, type, maxTokens, effort);
    }

    /** cachedPrefix: 바뀌지 않는 앞부분(과제, 정답 등). 프롬프트 캐시를 지원하는 회사에서는 재사용된다 */
    public <T> Result<T> json(String model, String system, String cachedPrefix, String user, Class<T> type, int maxTokens, String effort) {
        return json(model, system, cachedPrefix, user, type, maxTokens, effort, null);
    }

    public <T> Result<T> json(String model, String system, String cachedPrefix, String user, Class<T> type, int maxTokens, String effort, CacheHint hint) {
        Backend b = backend(model);
        ProviderBulkhead gate = gate(model);
        try {
            return gate.call(() -> b.json(model, system, cachedPrefix, user, type, maxTokens, effort, hint));
        } catch (OutputLimitException first) {
            // 생각 토큰이 한도를 다 써 빈 답이 오면 추론 강도를 한 단계 낮춰 한 번만 다시 부른다. 버린 토큰도 센다
            String lower = lowerEffort(effort);
            if (lower == null) throw first;
            try {
                Result<T> r = gate.call(() -> b.json(model, system, cachedPrefix, user, type, maxTokens, lower, hint));
                return new Result<>(r.value(), r.usage().plus(TokenUsage.of(first.inputTokens(), first.outputTokens())), true);
            } catch (OutputLimitException second) {
                throw new OutputLimitException(second.getMessage() + " (추론 강도 " + effort + "→" + lower + " 로 다시 불러도 끊김)",
                        first.inputTokens() + second.inputTokens(), first.outputTokens() + second.outputTokens(), true);
            }
        }
    }

    static String lowerEffort(String effort) {
        if (!has(effort)) return null;
        return switch (effort.strip().toLowerCase()) {
            case "xhigh", "max" -> "high";
            case "high" -> "medium";
            case "medium" -> "low";
            default -> null;
        };
    }

    public TextResult text(String model, String system, String user, int maxTokens, String effort) {
        return gate(model).call(() -> backend(model).text(model, system, user, maxTokens, effort));
    }

    /** 에이전트용: 도구는 실행하지 않고 모델이 고른 호출 목록만 돌려준다(루프는 부르는 쪽 몫). */
    public StepResult step(String model, String system, List<StepMessage> messages, List<ToolSpec> tools, int maxTokens, String effort) {
        return gate(model).call(() -> backend(model).step(model, system, messages, tools, maxTokens, effort));
    }

    private Backend backend(String model) {
        return "anthropic".equals(vendorOf(model)) ? anthropic : openai;
    }

    /** 공급자별 동시 호출 상한(pair.ai-http.max-concurrent-calls) */
    private ProviderBulkhead gate(String model) {
        return "anthropic".equals(vendorOf(model)) ? anthropicGate : openaiGate;
    }

    static String vendorOf(String model) {
        String m = model == null ? "" : model.strip().toLowerCase();
        if (m.startsWith("claude-")) return "anthropic";
        if (m.startsWith("gpt-")) return "openai";
        throw new AiUnavailableException("모르는 모델 이름입니다: " + model + " (claude-* 또는 gpt-* 여야 합니다)");
    }

    @Override
    public <T> Output<T> generate(String model, String system, String user, Class<T> type) {
        return generate(model, system, user, type, cfg.maxTokens(), cfg.effort());
    }

    @Override
    public <T> Output<T> generate(String model, String system, String user, Class<T> type, int maxTokens, String effort) {
        return generate(model, system, user, type, maxTokens, effort, null);
    }

    @Override
    public <T> Output<T> generate(String model, String system, String user, Class<T> type, int maxTokens, String effort, String cacheKey) {
        Result<T> r = json(model, system, null, user, type, maxTokens, effort, CacheHint.key(cacheKey));
        TokenUsage u = r.usage();
        return new Output<>(r.value(), u.input(), u.output(), u.cachedInput(), u.cacheWrite(), r.effortLowered());
    }

    /** 풀이 검사: 추론 강도는 pair.taskgen.solver-effort */
    @Override
    public String solve(String model, String prompt) {
        return solveCounted(model, prompt).text();
    }

    @Override
    public Solved solveCounted(String model, String prompt) {
        TextResult r = text(model, null, prompt, SOLVER_MAX_TOKENS, cfg.solverEffort());
        return new Solved(r.text(), r.inputTokens(), r.outputTokens());
    }

    /** 입력·출력 토큰, 캐시에서 읽은 입력 토큰, 캐시에 쓴 입력 토큰(Anthropic 만, 나머지 0). 네이티브 사용량(캐시 포함)이 없으면 Spring AI 공통 값 */
    @SuppressWarnings("DeconstructionCanBeUsed")
    static TokenUsage usageOf(ChatResponse res) {
        var usage = res.getMetadata().getUsage();
        if (usage.getNativeUsage() instanceof OpenAiApi.Usage u) {
            long cached = u.promptTokensDetails() != null ? SpringAi.n(u.promptTokensDetails().cachedTokens()) : 0;
            return new TokenUsage(SpringAi.n(u.promptTokens()), SpringAi.n(u.completionTokens()), cached, 0);
        }
        if (usage.getNativeUsage() instanceof AnthropicApi.Usage u) {
            // Anthropic 의 input_tokens 는 캐시 부분을 뺀 나머지라서 합쳐서 전체 입력으로 센다
            long read = SpringAi.n(u.cacheReadInputTokens());
            long write = SpringAi.n(u.cacheCreationInputTokens());
            return new TokenUsage(SpringAi.n(u.inputTokens()) + read + write, SpringAi.n(u.outputTokens()), read, write);
        }
        return TokenUsage.of(SpringAi.n(usage.getPromptTokens()), SpringAi.n(usage.getCompletionTokens()));
    }

    /** 실패 메시지용: 입력·출력 토큰과 그중 생각(reasoning) 토큰. 출력 토큰에는 생각 토큰이 들어 있다 */
    static String usageText(ChatResponse res) {
        TokenUsage u = usageOf(res);
        long reasoning = 0;
        if (res.getMetadata().getUsage().getNativeUsage() instanceof OpenAiApi.Usage nu && nu.completionTokenDetails() != null) {
            reasoning = SpringAi.n(nu.completionTokenDetails().reasoningTokens());
        }
        return "입력 " + u.input() + "·출력 " + u.output() + "(생각 " + reasoning + ")";
    }

    private static boolean has(String s) {
        return s != null && !s.isBlank();
    }

    static final class OpenAiBackend implements Backend {
        private final AiKeyProperties keys;
        private final ResponsesApi responses = new ResponsesApi();
        private final io.micrometer.observation.ObservationRegistry observations;
        private volatile ChatModel chatModel;

        OpenAiBackend(AiKeyProperties keys) {
            this(keys, io.micrometer.observation.ObservationRegistry.NOOP);
        }

        OpenAiBackend(AiKeyProperties keys, io.micrometer.observation.ObservationRegistry observations) {
            this.keys = keys;
            this.observations = observations;
        }

        OpenAiBackend(ChatModel chatModel) {
            this.keys = null;
            this.observations = io.micrometer.observation.ObservationRegistry.NOOP;
            this.chatModel = chatModel;
        }

        @SuppressWarnings("DataFlowIssue")
        private ChatModel chatModel() {
            if (chatModel == null) {
                synchronized (this) {
                    if (chatModel == null) {
                        if (!keys.hasOpenai()) {
                            throw new AiUnavailableException("OpenAI API 키(spring.ai.openai.api-key, 환경 변수 OPENAI_API_KEY)가 없어 OpenAI 모델을 부를 수 없습니다.");
                        }
                        chatModel = SpringAi.openAi(keys, observations);
                    }
                }
            }
            return chatModel;
        }

        private static OpenAiChatOptions.Builder options(String model, int maxTokens, String effort) {
            OpenAiChatOptions.Builder o = OpenAiChatOptions.builder().model(model).maxCompletionTokens(maxTokens);
            if (has(effort)) o.reasoningEffort(effort);
            return o;
        }

        @Override
        public <T> Result<T> json(String model, String system, String cachedPrefix, String user, Class<T> type, int maxTokens, String effort) {
            return json(model, system, cachedPrefix, user, type, maxTokens, effort, null);
        }

        @Override
        @SuppressWarnings("ConstantValue")
        public <T> Result<T> json(String model, String system, String cachedPrefix, String user, Class<T> type, int maxTokens, String effort, CacheHint hint) {
            ChatModel chat = chatModel();
            BeanOutputConverter<T> converter = new BeanOutputConverter<>(type);
            OpenAiChatOptions.Builder options = options(model, maxTokens, effort)
                    .responseFormat(new ResponseFormat(ResponseFormat.Type.JSON_SCHEMA, converter.getJsonSchema()));
            if (hint != null && has(hint.key())) options.promptCacheKey(hint.key());
            Prompt prompt = new Prompt(messages(system, cachedPrefix, user), options.build());
            ChatResponse res = SpringAi.call("OpenAI " + model, () -> chat.call(prompt));
            String text = SpringAi.text(res);
            boolean cut = SpringAi.finishReason(res).contains("length") || SpringAi.finishReason(res).contains("incomplete");
            if (cut || text.isBlank()) {
                String msg = "OpenAI 응답이 " + (text.isBlank() ? "비어 있습니다" : "한도에서 끊겼습니다") + " (finish=" + SpringAi.finishReason(res) + ", model=" + model + ", 한도=" + maxTokens + ", 추론 강도="
                        + (has(effort) ? effort : "기본") + ", 토큰 " + usageText(res) + "). 출력 한도를 늘리거나 추론 강도를 낮추세요.";
                if (cut) {
                    TokenUsage u = usageOf(res);
                    throw new OutputLimitException(msg, u.input(), u.output(), false);
                }
                throw new AiUnavailableException(msg);
            }
            T value;
            try {
                value = converter.convert(text);
            } catch (RuntimeException e) {
                throw new AiUnavailableException("OpenAI 결과를 읽지 못했습니다: " + e.getMessage());
            }
            if (value == null) throw new AiUnavailableException("OpenAI 결과가 비어 있습니다.");
            return new Result<>(value, usageOf(res), false);
        }

        @Override
        public TextResult text(String model, String system, String user, int maxTokens, String effort) {
            ChatModel chat = chatModel();
            Prompt prompt = new Prompt(messages(system, null, user), options(model, maxTokens, effort).build());
            ChatResponse res = SpringAi.call("OpenAI " + model, () -> chat.call(prompt));
            String text = SpringAi.text(res);
            if (text.isBlank()) throw new AiUnavailableException("OpenAI 응답이 비어 있습니다 (finish=" + SpringAi.finishReason(res) + ", model=" + model + ", 한도=" + maxTokens + ", 토큰 " + usageText(res) + ").");
            return new TextResult(text, usageOf(res));
        }

        @Override
        public StepResult step(String model, String system, List<StepMessage> messages, List<ToolSpec> tools, int maxTokens, String effort) {
            // Chat Completions 는 도구와 reasoning_effort 를 같이 못 쓴다(400). 도구 + 추론은 Responses API 로 보낸다
            // (Spring AI 1.1.8 에 없어 ModelClient 안에서 직접 부른다)
            if (!tools.isEmpty() && has(effort) && !"none".equalsIgnoreCase(effort)) {
                if (keys == null || !keys.hasOpenai()) throw new AiUnavailableException("OpenAI API 키(spring.ai.openai.api-key, 환경 변수 OPENAI_API_KEY)가 없어 OpenAI 모델을 부를 수 없습니다.");
                return responses.step(keys.openai(), model, system, messages, tools, maxTokens, effort);
            }
            ChatModel chat = chatModel();
            Prompt prompt = new Prompt(stepMessages(system, messages),
                    options(model, maxTokens, tools.isEmpty() ? effort : "none").toolCallbacks(toolCallbacks(tools)).internalToolExecutionEnabled(false).build());
            ChatResponse res = SpringAi.call("OpenAI " + model, () -> chat.call(prompt));
            return stepResult(res, "OpenAI", model);
        }
    }

    /** 상태를 서버에 두지 않고(store=false) 매번 전체 대화를 보낸다. 추론 항목(암호화된 채)은 raw 로 돌려주고 다음 호출 입력에 그대로 되돌려 보낸다. */
    static final class ResponsesApi {
        private static final ObjectMapper JSON = new ObjectMapper();
        private final String url;
        private final java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(20)).build();

        ResponsesApi() {
            this("https://api.openai.com/v1/responses");
        }

        ResponsesApi(String url) {
            this.url = url;
        }

        StepResult step(String apiKey, String model, String system, List<StepMessage> messages, List<ToolSpec> tools, int maxTokens, String effort) {
            String body = request(model, system, messages, tools, maxTokens, effort);
            long t0 = System.nanoTime();
            boolean ok = false;
            try {
                StepResult r = parse(post(apiKey, body), model);
                ok = true;
                AiMetrics.tokens("OpenAI", model, r.inputTokens(), r.outputTokens(), r.cachedInputTokens(), 0);
                return r;
            } finally {
                AiMetrics.call("OpenAI", model, ok, System.nanoTime() - t0);
            }
        }

        String request(String model, String system, List<StepMessage> messages, List<ToolSpec> tools, int maxTokens, String effort) {
            try {
                var root = JSON.createObjectNode();
                root.put("model", model);
                if (has(system)) root.put("instructions", system);
                root.put("max_output_tokens", maxTokens);
                root.put("store", false);
                root.putArray("include").add("reasoning.encrypted_content");
                root.putObject("reasoning").put("effort", effort);
                var tl = root.putArray("tools");
                for (ToolSpec t : tools) {
                    var o = tl.addObject();
                    o.put("type", "function");
                    o.put("name", t.name());
                    o.put("description", t.description());
                    o.set("parameters", JSON.readTree(t.inputSchema()));
                    o.put("strict", false);
                }
                var in = root.putArray("input");
                for (StepMessage m : messages) {
                    switch (m.role()) {
                        case "user" -> in.addObject().put("role", "user").put("content", m.text());
                        case "assistant" -> {
                            if (m.raw() != null && !m.raw().isBlank()) {
                                for (var item : JSON.readTree(m.raw())) in.add(item);
                            } else {
                                if (!m.text().isBlank()) in.addObject().put("role", "assistant").put("content", m.text());
                                for (ToolCall c : m.toolCalls()) {
                                    in.addObject().put("type", "function_call").put("call_id", c.id()).put("name", c.name())
                                            .put("arguments", c.arguments() == null || c.arguments().isBlank() ? "{}" : c.arguments());
                                }
                            }
                        }
                        case "tool" -> {
                            for (ToolResult r : m.toolResults()) {
                                in.addObject().put("type", "function_call_output").put("call_id", r.callId()).put("output", r.error() ? "ERROR: " + r.content() : r.content());
                            }
                        }
                        default -> throw new IllegalArgumentException("모르는 대화 역할입니다: " + m.role());
                    }
                }
                return JSON.writeValueAsString(root);
            } catch (java.io.IOException e) {
                throw new AiUnavailableException("OpenAI 요청을 만들지 못했습니다: " + e.getMessage());
            }
        }

        @SuppressWarnings("BusyWait")
        private String post(String apiKey, String body) {
            for (int attempt = 0; ; attempt++) {
                String err;
                boolean retry;
                try {
                    var req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url)).timeout(java.time.Duration.ofMinutes(8))
                            .header("Authorization", "Bearer " + apiKey).header("Content-Type", "application/json")
                            .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body, java.nio.charset.StandardCharsets.UTF_8)).build();
                    var res = http.send(req, java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
                    if (res.statusCode() / 100 == 2) return res.body();
                    String b = res.body() == null ? "" : res.body();
                    if (SpringAi.creditExhausted(b)) throw new AiUnavailableException(SpringAi.creditMessage("OpenAI"));
                    err = "HTTP " + res.statusCode() + " " + (b.length() > 600 ? b.substring(0, 600) : b);
                    retry = res.statusCode() == 429 || res.statusCode() >= 500;
                } catch (java.io.IOException e) {
                    err = "연결 실패: " + e.getMessage();
                    retry = true;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AiUnavailableException("OpenAI 호출이 중단됐습니다.");
                }
                if (!retry || attempt >= SpringAi.MAX_RETRIES) throw new AiUnavailableException("OpenAI(Responses) 호출 실패: " + err);
                long wait = SpringAi.BACKOFF_MILLIS << attempt;
                try {
                    Thread.sleep(wait + java.util.concurrent.ThreadLocalRandom.current().nextLong(wait / 4 + 1));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AiUnavailableException("OpenAI 호출이 중단됐습니다.");
                }
            }
        }

        StepResult parse(String resp, String model) {
            try {
                var root = JSON.readTree(resp);
                StringBuilder text = new StringBuilder();
                List<ToolCall> calls = new ArrayList<>();
                var raw = JSON.createArrayNode();
                for (var item : root.path("output")) {
                    String type = item.path("type").asText();
                    if ("reasoning".equals(type)) {
                        raw.add(item);
                    } else if ("function_call".equals(type)) {
                        raw.add(item);
                        calls.add(new ToolCall(item.path("call_id").asText(), item.path("name").asText(), item.path("arguments").asText("{}")));
                    } else if ("message".equals(type)) {
                        raw.add(item);
                        for (var c : item.path("content")) {
                            String ct = c.path("type").asText();
                            if ("output_text".equals(ct)) text.append(text.isEmpty() ? "" : "\n").append(c.path("text").asText());
                            else if ("refusal".equals(ct)) throw new AiUnavailableException("OpenAI 가 요청을 거절했습니다(refusal).");
                        }
                    }
                }
                var usage = root.path("usage");
                long in = usage.path("input_tokens").asLong(), out = usage.path("output_tokens").asLong();
                long cached = usage.path("input_tokens_details").path("cached_tokens").asLong();
                String status = root.path("status").asText("completed");
                if (text.isEmpty() && calls.isEmpty()) {
                    String msg = "OpenAI 응답이 비어 있습니다 (status=" + status + ", model=" + model + ", 토큰 입력 " + in + "·출력 " + out + ").";
                    if ("incomplete".equals(status)) throw new OutputLimitException(msg, in, out, false);
                    throw new AiUnavailableException(msg);
                }
                String finish = calls.isEmpty() ? ("incomplete".equals(status) ? "length" : "stop") : "tool_calls";
                return new StepResult(text.toString(), calls, in, out, cached, 0, finish, JSON.writeValueAsString(raw));
            } catch (java.io.IOException e) {
                throw new AiUnavailableException("OpenAI 응답을 읽지 못했습니다: " + e.getMessage());
            }
        }
    }

    static final class AnthropicBackend implements Backend {
        /** 이보다 큰 스키마는 엄격 모드(문법으로 출력을 강제)를 쓰지 않는다. Anthropic 이 "compiled grammar is too large"(400)로 거절한다 */
        static final int STRICT_MAX_SCHEMA_CHARS = 4000;
        private static final String GRAMMAR_TOO_LARGE = "grammar is too large";

        private final AiKeyProperties keys;
        /** 추론 강도는 요청 본문에 직접 넣는 인터셉터(AnthropicEffortInterceptor)라 강도마다 모델을 하나씩 둔다 */
        private final Map<String, ChatModel> models = new ConcurrentHashMap<>();
        private final java.util.function.Function<String, ChatModel> factory;
        /** 켜면 에이전트 루프에서 서명 있는 생각 블록을 받아 다음 요청에 그대로 되돌려 보낸다(pair.ai.keep-thinking, 기본 꺼짐) */
        private final boolean keepThinking;
        /** keepThinking 과 함께 켜면 에이전트 루프 요청에 thinking(adaptive)을 넣어 모델이 생각하게 한다(pair.ai.request-thinking, 기본 꺼짐). 안 넣으면 모델이 생각하지 않아 보존할 블록이 없다 */
        private final boolean requestThinking;

        AnthropicBackend(AiKeyProperties keys) {
            this(keys, io.micrometer.observation.ObservationRegistry.NOOP);
        }

        AnthropicBackend(AiKeyProperties keys, io.micrometer.observation.ObservationRegistry observations) {
            this(keys, observations, CacheTtlPolicy.LEGACY);
        }

        AnthropicBackend(AiKeyProperties keys, io.micrometer.observation.ObservationRegistry observations, CacheTtlPolicy cacheTtl) {
            this(keys, observations, cacheTtl, false);
        }

        AnthropicBackend(AiKeyProperties keys, io.micrometer.observation.ObservationRegistry observations, CacheTtlPolicy cacheTtl, boolean keepThinking) {
            this(keys, observations, cacheTtl, keepThinking, false);
        }

        AnthropicBackend(AiKeyProperties keys, io.micrometer.observation.ObservationRegistry observations, CacheTtlPolicy cacheTtl, boolean keepThinking,
                boolean requestThinking) {
            this(keys, e -> SpringAi.anthropic(keys, e, observations, cacheTtl), keepThinking, requestThinking);
        }

        AnthropicBackend(AiKeyProperties keys, java.util.function.Function<String, ChatModel> factory) {
            this(keys, factory, false);
        }

        AnthropicBackend(AiKeyProperties keys, java.util.function.Function<String, ChatModel> factory, boolean keepThinking) {
            this(keys, factory, keepThinking, false);
        }

        AnthropicBackend(AiKeyProperties keys, java.util.function.Function<String, ChatModel> factory, boolean keepThinking, boolean requestThinking) {
            this.keys = keys;
            this.factory = factory;
            this.keepThinking = keepThinking;
            this.requestThinking = requestThinking;
        }

        private ChatModel chatModel(String effort) {
            if (!keys.hasAnthropic()) {
                throw new AiUnavailableException("Anthropic API 키(spring.ai.anthropic.api-key, 환경 변수 ANTHROPIC_API_KEY)가 없어 Claude 모델을 부를 수 없습니다.");
            }
            String key = !has(effort) || effort.equalsIgnoreCase("none") ? "" : effort.toLowerCase();
            return models.computeIfAbsent(key, factory);
        }

        private static final class ParseFailure extends RuntimeException {
            ParseFailure(String m) {
                super(m);
            }
        }

        /**
         * 스키마가 작으면 엄격 모드(outputSchema), 크면 엄격 모드 없이 스키마를 안내 글로만 보내고 코드에서 읽는다.
         * 엄격 모드가 "문법이 너무 크다"고 거절하면 엄격 모드 없이 다시 부른다. 읽지 못하면 1번 더 부른다. 토큰은 모든 호출을 합친다
         */
        @Override
        public <T> Result<T> json(String model, String system, String cachedPrefix, String user, Class<T> type, int maxTokens, String effort) {
            return json(model, system, cachedPrefix, user, type, maxTokens, effort, null);
        }

        @Override
        public <T> Result<T> json(String model, String system, String cachedPrefix, String user, Class<T> type, int maxTokens, String effort, CacheHint hint) {
            ChatModel chat = chatModel(effort);
            boolean cache = hint == null || !hint.off();
            BeanOutputConverter<T> converter = new BeanOutputConverter<>(type);
            boolean strict = converter.getJsonSchema().length() <= STRICT_MAX_SCHEMA_CHARS;
            TokenUsage[] sum = {TokenUsage.ZERO};
            ParseFailure last = null;
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    return one(chat, model, system, cachedPrefix, user, converter, strict, maxTokens, cache, sum);
                } catch (ParseFailure e) {
                    last = e;
                } catch (AiUnavailableException e) {
                    if (!strict || !String.valueOf(e.getMessage()).contains(GRAMMAR_TOO_LARGE)) throw e;
                    strict = false;
                    attempt--;
                }
            }
            throw new AiUnavailableException("Claude 결과를 읽지 못했습니다(2번 시도): " + Objects.requireNonNull(last).getMessage());
        }

        @SuppressWarnings("ConstantValue")
        private <T> Result<T> one(ChatModel chat, String model, String system, String cachedPrefix, String user, BeanOutputConverter<T> converter,
                boolean strict, int maxTokens, boolean cache, TokenUsage[] sum) {
            AnthropicChatOptions.Builder options = AnthropicChatOptions.builder().model(model).maxTokens(maxTokens);
            String sys = system;
            if (strict) options.outputSchema(converter.getJsonSchema());
            else sys = (has(system) ? system + "\n\n" : "") + converter.getFormat();
            if (cache && (has(sys) || has(cachedPrefix))) options.cacheOptions(AnthropicCacheOptions.builder().strategy(AnthropicCacheStrategy.SYSTEM_ONLY).build());
            Prompt prompt = new Prompt(messages(sys, cachedPrefix, user), options.build());
            ChatResponse res = SpringAi.call("Claude " + model, () -> chat.call(prompt));
            sum[0] = sum[0].plus(usageOf(res));
            String finish = SpringAi.finishReason(res);
            if (finish.contains("refusal")) throw new AiUnavailableException("Claude 가 요청을 거절했습니다(refusal).");
            String text = SpringAi.text(res);
            boolean cut = finish.contains("max_tokens") || finish.contains("length");
            if (cut || text.isBlank()) {
                // 글이 일부 있어도 한도에서 끊긴 글은 JSON 이 닫히지 않아 같은 호출을 다시 불러도 같다. 낮은 추론 강도 재시도로 넘긴다
                String msg = "Claude 응답이 " + (text.isBlank() ? "비어 있습니다" : "한도에서 끊겼습니다") + " (finish=" + finish + ", model=" + model + ", 한도=" + maxTokens + "). 출력 한도를 늘리세요.";
                if (cut) throw new OutputLimitException(msg, sum[0].input(), sum[0].output(), false);
                throw new AiUnavailableException(msg);
            }
            T value;
            try {
                value = converter.convert(text);
            } catch (RuntimeException e) {
                throw new ParseFailure(e.getMessage());
            }
            if (value == null) throw new ParseFailure("결과가 비어 있습니다.");
            return new Result<>(value, sum[0], false);
        }

        @Override
        public TextResult text(String model, String system, String user, int maxTokens, String effort) {
            ChatModel chat = chatModel(effort);
            Prompt prompt = new Prompt(messages(system, null, user), AnthropicChatOptions.builder().model(model).maxTokens(maxTokens).build());
            ChatResponse res = SpringAi.call("Claude " + model, () -> chat.call(prompt));
            String text = SpringAi.text(res);
            if (text.isBlank()) throw new AiUnavailableException("Claude 응답이 비어 있습니다 (finish=" + SpringAi.finishReason(res) + ").");
            return new TextResult(text, usageOf(res));
        }

        @Override
        public StepResult step(String model, String system, List<StepMessage> messages, List<ToolSpec> tools, int maxTokens, String effort) {
            ChatModel chat = chatModel(effort);
            AnthropicChatOptions.Builder options = AnthropicChatOptions.builder().model(model).maxTokens(maxTokens)
                    .toolCallbacks(toolCallbacks(strictMarked(tools))).internalToolExecutionEnabled(false);
            // 도구 정의와 시스템 글은 루프 동안 바뀌지 않으므로 캐시한다(대화 기록은 AnthropicEffortInterceptor 의 자동 캐시)
            options.cacheOptions(AnthropicCacheOptions.builder().strategy(AnthropicCacheStrategy.SYSTEM_AND_TOOLS).build());
            Prompt prompt = new Prompt(stepMessages(system, messages), options.build());
            if (!keepThinking && !requestThinking) return stepResult(SpringAi.call("Claude " + model, () -> chat.call(prompt)), "Claude", model);
            // 보존 없이 thinking 만 요청하는 조합은 측정용(보존하지 않으면 도구 호출 다음 턴이 400 으로 거절되는지 보려고)
            List<String> saved = keepThinking ? messages.stream().filter(m -> "assistant".equals(m.role())).map(StepMessage::raw).toList() : List.of();
            ThinkingRelay relay = ThinkingRelay.open(saved, requestThinking);
            try {
                StepResult r = stepResult(SpringAi.call("Claude " + model, () -> chat.call(prompt)), "Claude", model);
                if (!keepThinking) return r;
                if (relay.captured() != null) log.info("Claude 생각 블록 보존: {} {}자", model, relay.captured().length());
                return new StepResult(r.text(), r.toolCalls(), r.inputTokens(), r.outputTokens(), r.cachedInputTokens(), r.cacheWriteTokens(), r.finishReason(), relay.captured());
            } finally {
                ThinkingRelay.close();
            }
        }
    }

    // ── 가짜(부하 테스트) ─────────────────────────────

    /**
     * 모델을 부르지 않고 기다리기만 하는 구현. 구조화 출력은 빈 JSON 을 type 으로 읽어 돌려준다(목록은 빈 목록, 나머지는 기본값).
     * 채점에서는 "판정 체크에 걸린 것 없음"이 된다. 토큰은 0 으로 센다.
     */
    static final class FakeBackend implements Backend {
        private static final ObjectMapper EMPTY = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, false)
                .setDefaultSetterInfo(JsonSetter.Value.forValueNulls(Nulls.AS_EMPTY));

        private final java.time.Duration latency;
        private final double jitter;

        FakeBackend(java.time.Duration latency, double jitter) {
            this.latency = latency;
            this.jitter = Math.clamp(jitter, 0, 1);
        }

        @Override
        public <T> Result<T> json(String model, String system, String cachedPrefix, String user, Class<T> type, int maxTokens, String effort) {
            pause();
            try {
                return new Result<>(EMPTY.readValue("{}", type), 0, 0, 0);
            } catch (java.io.IOException e) {
                throw new AiUnavailableException("가짜 AI 가 " + type.getSimpleName() + " 빈 결과를 만들지 못했습니다: " + e.getMessage());
            }
        }

        @Override
        public TextResult text(String model, String system, String user, int maxTokens, String effort) {
            pause();
            return new TextResult("(가짜 AI 응답)", 0, 0, 0);
        }

        @Override
        public StepResult step(String model, String system, List<StepMessage> messages, List<ToolSpec> tools, int maxTokens, String effort) {
            pause();
            return new StepResult("(가짜 AI 응답)", List.of(), 0, 0, 0, "stop");
        }

        private void pause() {
            double factor = 1 + (java.util.concurrent.ThreadLocalRandom.current().nextDouble() * 2 - 1) * jitter;
            try {
                Thread.sleep(Math.max(0, Math.round(latency.toMillis() * factor)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AiUnavailableException("가짜 AI 호출이 중단됐습니다.");
            }
        }
    }


    /** 도구 정의만 알려 주는 껍데기. Spring AI 가 요청에 도구 목록을 싣는 데만 쓰고, 실행은 하지 않는다(내부 도구 실행을 끈다) */
    private record SchemaOnlyTool(ToolDefinition definition) implements ToolCallback {
        @Override
        @NonNull
        public ToolDefinition getToolDefinition() {
            return definition;
        }

        @Override
        @NonNull
        public String call(@NonNull String toolInput) {
            throw new IllegalStateException("도구는 ModelClient 가 실행하지 않습니다: " + definition.name());
        }
    }

    /**
     * strict 를 원하는 도구의 스키마 맨 위에 표시(AnthropicEffortInterceptor.STRICT_MARK)를 단다. 인터셉터가 표시를 떼고 도구에 strict:true 를 넣는다.
     * Anthropic 엄격 모드는 모든 객체에 additionalProperties:false 가 있어야 하고 minimum, maxLength 같은 제약을 받지 않아서, 못 맞추는 스키마는 표시하지 않는다
     */
    static List<ToolSpec> strictMarked(List<ToolSpec> tools) {
        if (tools == null) return List.of();
        List<ToolSpec> out = new ArrayList<>();
        for (ToolSpec t : tools) {
            if (!t.strict()) {
                out.add(t);
                continue;
            }
            try {
                JsonNode schema = SCHEMA_PARSER.readTree(t.inputSchema());
                if (schema instanceof ObjectNode root && strictCompatible(withoutBounds(root))) {
                    root.put(AnthropicEffortInterceptor.STRICT_MARK, true);
                    out.add(new ToolSpec(t.name(), t.description(), root.toString(), true));
                    continue;
                }
                log.warn("도구 {} 의 스키마가 엄격 모드 조건을 못 맞춰 일반 도구로 보냅니다", t.name());
            } catch (java.io.IOException e) {
                log.warn("도구 {} 의 스키마를 읽지 못해 일반 도구로 보냅니다: {}", t.name(), e.getMessage());
            }
            out.add(t);
        }
        return out;
    }

    private static final ObjectMapper SCHEMA_PARSER = new ObjectMapper();
    private static final java.util.Set<String> STRICT_FORBIDDEN = java.util.Set.of(
            "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf", "minLength", "maxLength", "maxItems", "pattern", "$ref", "oneOf", "allOf", "not");

    /**
     * 엄격 모드가 받지 않는 minimum, maximum 을 스키마에서 떼어 낸다(제자리에서 고치고 같은 스키마를 돌려준다).
     * 이 두 제약은 모델이 낸 답을 받는 쪽(AgentSchemaService.check)이 다시 검사하므로 모델에게 보내는 스키마에서만 빠진다
     */
    static JsonNode withoutBounds(JsonNode schema) {
        if (!(schema instanceof ObjectNode node)) return schema;
        node.remove("minimum");
        node.remove("maximum");
        JsonNode props = node.path("properties");
        for (java.util.Iterator<String> it = props.fieldNames(); it.hasNext();) withoutBounds(props.get(it.next()));
        withoutBounds(node.get("items"));
        return schema;
    }

    /** 모든 객체가 additionalProperties:false 이고, 엄격 모드가 받지 않는 키워드가 없고, required 가 빠지지 않았는지 */
    static boolean strictCompatible(JsonNode schema) {
        if (schema == null || !schema.isObject()) return true;
        for (String k : STRICT_FORBIDDEN) if (schema.has(k)) return false;
        if (schema.has("minItems") && schema.get("minItems").asInt() > 1) return false;
        if ("object".equals(schema.path("type").asText())) {
            if (!schema.path("additionalProperties").isBoolean() || schema.get("additionalProperties").asBoolean()) return false;
            JsonNode props = schema.path("properties");
            JsonNode required = schema.path("required");
            for (java.util.Iterator<String> it = props.fieldNames(); it.hasNext();) {
                String f = it.next();
                boolean listed = false;
                for (JsonNode r : required) listed |= f.equals(r.asText());
                if (!listed) return false;
                if (!strictCompatible(props.get(f))) return false;
            }
        }
        return strictCompatible(schema.get("items"));
    }

    static List<ToolCallback> toolCallbacks(List<ToolSpec> tools) {
        List<ToolCallback> out = new ArrayList<>();
        for (ToolSpec t : tools == null ? List.<ToolSpec>of() : tools) {
            out.add(new SchemaOnlyTool(ToolDefinition.builder().name(t.name()).description(t.description()).inputSchema(t.inputSchema()).build()));
        }
        return out;
    }

    static List<Message> stepMessages(String system, List<StepMessage> messages) {
        List<Message> out = new ArrayList<>();
        if (has(system)) out.add(new SystemMessage(system));
        for (StepMessage m : messages) {
            switch (m.role()) {
                case "user" -> out.add(new UserMessage(m.text()));
                case "assistant" -> out.add(AssistantMessage.builder().content(m.text()).properties(Map.of())
                        .toolCalls(m.toolCalls().stream().map(c -> new AssistantMessage.ToolCall(c.id(), "function", c.name(), c.arguments())).toList())
                        .build());
                case "tool" -> out.add(ToolResponseMessage.builder().responses(m.toolResults().stream()
                        .map(r -> new ToolResponseMessage.ToolResponse(r.callId(), r.name(), r.error() ? "ERROR: " + r.content() : r.content())).toList())
                        .build());
                default -> throw new IllegalArgumentException("모르는 대화 역할입니다: " + m.role());
            }
        }
        return out;
    }

    /** 응답에서 글(생각 블록은 뺀다)과 도구 호출을 모은다. Claude 는 도구 호출을 별도 결과로 돌려주므로 모든 결과를 본다 */
    @SuppressWarnings("ConstantValue")
    static StepResult stepResult(ChatResponse res, String provider, String model) {
        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        String finish = "none";
        for (Generation g : res.getResults() == null ? List.<Generation>of() : res.getResults()) {
            AssistantMessage a = g.getOutput();
            if (a == null) continue;
            if (g.getMetadata() != null && g.getMetadata().getFinishReason() != null) finish = g.getMetadata().getFinishReason().toLowerCase();
            for (AssistantMessage.ToolCall c : a.getToolCalls()) calls.add(new ToolCall(c.id(), c.name(), c.arguments()));
            boolean thinking = a.getMetadata() != null && (a.getMetadata().containsKey("signature") || a.getMetadata().containsKey("data"));
            if (!thinking && a.getText() != null && !a.getText().isBlank()) text.append(text.isEmpty() ? "" : "\n").append(a.getText());
        }
        if (finish.contains("refusal")) throw new AiUnavailableException(provider + " 가 요청을 거절했습니다(refusal).");
        if (text.isEmpty() && calls.isEmpty()) {
            String msg = provider + " 응답이 비어 있습니다 (finish=" + finish + ", model=" + model + ", 토큰 " + usageText(res) + ").";
            if (finish.contains("length") || finish.contains("max_tokens")) {
                TokenUsage u = usageOf(res);
                throw new OutputLimitException(msg, u.input(), u.output(), false);
            }
            throw new AiUnavailableException(msg);
        }
        return new StepResult(text.toString(), calls, usageOf(res), finish, null);
    }

    private static List<Message> messages(String system, String cachedPrefix, String user) {
        List<Message> out = new ArrayList<>();
        String sys = has(cachedPrefix) ? (has(system) ? system + "\n\n" + cachedPrefix : cachedPrefix) : system;
        if (has(sys)) out.add(new SystemMessage(sys));
        out.add(new UserMessage(user));
        return out;
    }
}
