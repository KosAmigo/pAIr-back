package com.pair.infra.ai;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import com.pair.domain.attempt.dto.ChatTurnStateDto.AssistantRequest;
import com.pair.global.config.AiKeyProperties;

import io.micrometer.observation.ObservationRegistry;

@Component
public class AssistantClient {

    private static final Duration STREAM_IDLE = Duration.ofSeconds(30);

    /** finishReason: stop, length(한도에 걸려 잘림) 등. reasoningTokens: 추론에 쓴 토큰(출력 토큰에 포함, 출력 가격으로 과금). */
    public record Reply(String text, String model, long inputTokens, long outputTokens, long reasoningTokens, String finishReason, long latencyMs) {}

    private final AiKeyProperties keys;
    private final String fallbackModel;
    private final ObservationRegistry observations;
    private volatile OpenAiChatModel chatModel;
    private volatile AnthropicChatModel fallbackChatModel;

    /** fallbackModel: OpenAI 호출이 실패했을 때 대신 쓸 Claude 모델. 비어 있으면 대체하지 않는다 */
    @org.springframework.beans.factory.annotation.Autowired
    public AssistantClient(AiKeyProperties keys, @Value("${pair.assistant.fallback-model:}") String fallbackModel,
            org.springframework.beans.factory.ObjectProvider<ObservationRegistry> observations) {
        this.keys = keys;
        this.fallbackModel = fallbackModel == null ? "" : fallbackModel.trim();
        this.observations = observations.getIfAvailable(() -> ObservationRegistry.NOOP);
    }

    AssistantClient(AiKeyProperties keys, String fallbackModel) {
        this.keys = keys;
        this.fallbackModel = fallbackModel == null ? "" : fallbackModel.trim();
        this.observations = ObservationRegistry.NOOP;
    }

    /** OpenAI 가 안 될 때 Claude 로 넘길 수 있는지(모델 이름과 Anthropic 키가 모두 있을 때) */
    public boolean hasFallback() {
        return !fallbackModel.isEmpty() && keys.hasAnthropic();
    }

    private AnthropicChatModel fallbackChatModel(String effort) {
        if (fallbackChatModel == null) {
            synchronized (this) {
                if (fallbackChatModel == null) fallbackChatModel = SpringAi.anthropic(keys, effort, observations);
            }
        }
        return fallbackChatModel;
    }

    private OpenAiChatModel chatModel() {
        if (chatModel == null) {
            synchronized (this) {
                if (chatModel == null) {
                    if (!keys.hasOpenai()) {
                        throw new AiUnavailableException("OpenAI API 키(spring.ai.openai.api-key, 환경 변수 OPENAI_API_KEY)가 없어 AI 어시스턴트를 호출할 수 없습니다.");
                    }
                    chatModel = SpringAi.openAi(keys, observations);
                }
            }
        }
        return chatModel;
    }

    public Reply stream(AssistantRequest req, Consumer<String> onDelta) {
        return consume(chatModel().stream(prompt(req, true)), req.model(), "OpenAI 스트리밍", onDelta);
    }

    /** {@link #stream} 과 같되 대체 모델(Claude)로 받는다. OpenAI 가 글자를 보내기 전에 실패했을 때만 부른다 */
    public Reply streamFallback(AssistantRequest req, Consumer<String> onDelta) {
        return consume(fallbackChatModel(req.reasoningEffort()).stream(fallbackPrompt(req)), fallbackModel, "Claude 스트리밍", onDelta);
    }

    /** 사용량(토큰)은 마지막 조각에 실려 오도록 stream_options.include_usage 를 켠다. */
    @SuppressWarnings("ConstantValue")
    private Reply consume(Flux<ChatResponse> flux, String model, String label, Consumer<String> onDelta) {
        StringBuilder text = new StringBuilder();
        long[] usage = new long[3]; // 입력, 출력, 추론
        String[] meta = {model, "none"};
        long started = System.nanoTime();
        try {
            // 조각과 조각 사이가 STREAM_IDLE 보다 길면 끊는다(전체 5분 제한을 기다리지 않고 멈춘 연결을 놓기 위해)
            flux.timeout(STREAM_IDLE).doOnNext(chunk -> {
                for (Generation g : chunk.getResults()) {
                    String t = g.getOutput() == null ? null : g.getOutput().getText();
                    if (t != null && !t.isEmpty()) {
                        text.append(t);
                        onDelta.accept(t);
                    }
                    String f = g.getMetadata() == null ? null : g.getMetadata().getFinishReason();
                    if (f != null && !f.isBlank()) meta[1] = f.toLowerCase();
                }
                if (chunk.getMetadata() != null) {
                    if (chunk.getMetadata().getModel() != null && !chunk.getMetadata().getModel().isBlank()) meta[0] = chunk.getMetadata().getModel();
                    var u = chunk.getMetadata().getUsage();
                    if (u != null) {
                        usage[0] = Math.max(usage[0], SpringAi.n(u.getPromptTokens()));
                        usage[1] = Math.max(usage[1], SpringAi.n(u.getCompletionTokens()));
                        if (u.getNativeUsage() instanceof OpenAiApi.Usage x && x.completionTokenDetails() != null) {
                            usage[2] = Math.max(usage[2], SpringAi.n(x.completionTokenDetails().reasoningTokens()));
                        }
                    }
                }
            }).blockLast(Duration.ofMinutes(5));
        } catch (AiUnavailableException e) {
            AiMetrics.call(label, meta[0], false, System.nanoTime() - started);
            throw e;
        } catch (RuntimeException e) {
            AiMetrics.call(label, meta[0], false, System.nanoTime() - started);
            throw SpringAi.unavailable(label.startsWith("Claude") ? "Claude" : "OpenAI", e);
        }
        long ms = (System.nanoTime() - started) / 1_000_000;
        AiMetrics.call(label, meta[0], true, System.nanoTime() - started);
        AiMetrics.tokens(label, meta[0], usage[0], usage[1]);
        return new Reply(text.toString(), meta[0], usage[0], usage[1], usage[2], meta[1], ms);
    }

    private static List<Message> messages(AssistantRequest req) {
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(req.systemPrompt()));
        for (com.pair.domain.attempt.dto.ChatTurnStateDto.Message m : req.messages()) {
            messages.add("user".equals(m.role()) ? new UserMessage(m.content()) : new AssistantMessage(m.content()));
        }
        return messages;
    }

    private Prompt fallbackPrompt(AssistantRequest req) {
        return new Prompt(messages(req), AnthropicChatOptions.builder().model(fallbackModel).maxTokens((int) req.maxOutputTokens()).build());
    }

    private Prompt prompt(AssistantRequest req, boolean streamUsage) {
        List<Message> messages = messages(req);
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder()
                .model(req.model())
                .maxCompletionTokens((int) req.maxOutputTokens());
        if (req.reasoningEffort() != null && !req.reasoningEffort().isBlank()) options.reasoningEffort(req.reasoningEffort());
        if (streamUsage) options.streamUsage(true);
        return new Prompt(messages, options.build());
    }

    public Reply send(AssistantRequest req) {
        long started = System.nanoTime();
        ChatResponse res = SpringAi.call("OpenAI", () -> chatModel().call(prompt(req, false)));
        long ms = (System.nanoTime() - started) / 1_000_000;
        String text = SpringAi.text(res);
        OpenAiApi.Usage u = res.getMetadata().getUsage().getNativeUsage() instanceof OpenAiApi.Usage x ? x : null;
        long in = u != null && u.promptTokens() != null ? u.promptTokens() : SpringAi.n(res.getMetadata().getUsage().getPromptTokens());
        long out = u != null && u.completionTokens() != null ? u.completionTokens() : SpringAi.n(res.getMetadata().getUsage().getCompletionTokens());
        long reasoning = u != null && u.completionTokenDetails() != null ? SpringAi.n(u.completionTokenDetails().reasoningTokens()) : 0;
        String model = res.getMetadata().getModel() == null || res.getMetadata().getModel().isBlank() ? req.model() : res.getMetadata().getModel();
        return new Reply(text, model, in, out, reasoning, SpringAi.finishReason(res), ms);
    }

    /** {@link #send} 와 같되 대체 모델(Claude)로 받는다 */
    public Reply sendFallback(AssistantRequest req) {
        long started = System.nanoTime();
        ChatResponse res = SpringAi.call("Claude", () -> fallbackChatModel(req.reasoningEffort()).call(fallbackPrompt(req)));
        long ms = (System.nanoTime() - started) / 1_000_000;
        var usage = res.getMetadata().getUsage();
        String model = res.getMetadata().getModel() == null || res.getMetadata().getModel().isBlank() ? fallbackModel : res.getMetadata().getModel();
        return new Reply(SpringAi.text(res), model, SpringAi.n(usage.getPromptTokens()), SpringAi.n(usage.getCompletionTokens()), 0,
                SpringAi.finishReason(res), ms);
    }
}
