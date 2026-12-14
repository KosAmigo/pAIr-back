package com.pair.infra.ai;

import java.util.List;
import java.util.function.Supplier;

import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.anthropic.api.AnthropicApi;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.web.client.RestClient;

import com.pair.global.config.AiKeyProperties;

import io.micrometer.observation.ObservationRegistry;

/**
 * Spring AI 자동 설정은 기본 temperature(OpenAI 0.7, Anthropic 0.8)를 넣는데, 최신 추론 모델은 temperature 를 받지 않는다.
 * 그래서 모델은 빌더로 직접 만들고 temperature 는 비워 둔다(모델 기본값 사용). 모델 이름과 옵션은 호출마다 넘긴다.
 */
final class SpringAi {

    private SpringAi() {
    }

    /**
     * 모델 서버로 나가는 RestClient. 연결·응답 대기 시간을 둔다(안 두면 제공사가 멈출 때 스레드가 끝없이 기다린다).
     * 응답 대기는 응답 머리글이 올 때까지이고, 응답을 받는 중에는 걸리지 않는다.
     */
    static RestClient.Builder rest(AiKeyProperties keys) {
        java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().connectTimeout(keys.connectTimeout()).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(keys.readTimeout());
        return RestClient.builder().requestFactory(factory);
    }

    /**
     * Spring AI 모델 자체의 재시도(기본 10번, 지수 백오프)는 끈다. 429, 5xx 재시도는 {@link #call}이 한 곳에서만 한다.
     * 두 겹이면 장애 때 한 호출이 3번 x 10번 = 수십 번 요청을 보내고 스레드를 오래 붙잡는다.
     */
    private static RetryTemplate noRetry() {
        return RetryTemplate.builder().maxAttempts(1).build();
    }

    static OpenAiChatModel openAi(AiKeyProperties keys) {
        return openAi(keys, ObservationRegistry.NOOP);
    }

    /** observations: 모델 호출마다 Spring AI 가 관측(스팬, 호출 시간과 토큰 지표)을 남기는 곳. AiMetrics 와 따로 쌓인다 */
    static OpenAiChatModel openAi(AiKeyProperties keys, ObservationRegistry observations) {
        return OpenAiChatModel.builder()
                .openAiApi(OpenAiApi.builder().apiKey(keys.openai()).restClientBuilder(rest(keys)).build())
                .defaultOptions(OpenAiChatOptions.builder().build())
                .retryTemplate(noRetry())
                .observationRegistry(observations)
                .build();
    }

    static AnthropicChatModel anthropic(AiKeyProperties keys, String effort) {
        return anthropic(keys, effort, ObservationRegistry.NOOP);
    }

    /** effort: 추론 강도(low/medium/high/...). Spring AI 1.1 에 옵션이 없어 요청에 직접 넣는다 (AnthropicEffortInterceptor). */
    static AnthropicChatModel anthropic(AiKeyProperties keys, String effort, ObservationRegistry observations) {
        return anthropic(keys, effort, observations, CacheTtlPolicy.LEGACY);
    }

    /** cacheTtl: 단계별 캐시 유지 시간(pair.ai.cache-ttl). 요청을 보낼 때 CacheScope 의 단계 이름으로 고른다 */
    static AnthropicChatModel anthropic(AiKeyProperties keys, String effort, ObservationRegistry observations, CacheTtlPolicy cacheTtl) {
        RestClient.Builder rest = rest(keys).requestInterceptor(new AnthropicEffortInterceptor(effort, cacheTtl));
        return AnthropicChatModel.builder()
                .anthropicApi(AnthropicApi.builder().apiKey(keys.anthropic()).restClientBuilder(rest).build())
                .defaultOptions(AnthropicChatOptions.builder().build())
                .retryTemplate(noRetry())
                .observationRegistry(observations)
                .build();
    }

    /** 호출 시간·성공 여부·토큰을 지표로 남긴다. 어떤 예외든 시간은 error 로 기록하고 그대로 다시 던진다. */
    @SuppressWarnings("ConstantValue")
    private static ChatResponse measured(String provider, Supplier<ChatResponse> call, long started) {
        boolean ok = false;
        String model = "unknown";
        try {
            ChatResponse res = call.get();
            if (res == null) throw new AiUnavailableException(provider + " 응답이 비어 있습니다.");
            var meta = res.getMetadata();
            if (meta != null && meta.getModel() != null && !meta.getModel().isBlank()) model = meta.getModel();
            if (meta != null && meta.getUsage() != null) {
                TokenUsage cache = ModelClient.usageOf(res);
                AiMetrics.tokens(provider, model, n(meta.getUsage().getPromptTokens()), n(meta.getUsage().getCompletionTokens()), cache.cachedInput(), cache.cacheWrite());
            }
            ok = true;
            return res;
        } finally {
            AiMetrics.call(provider, model, ok, System.nanoTime() - started);
        }
    }

    static AiUnavailableException unavailable(String provider, RuntimeException e) {
        String m = e.getMessage() == null ? "null" : e.getMessage();
        if (creditExhausted(m)) return new AiUnavailableException(creditMessage(provider));
        if (m.contains("401")) return new AiUnavailableException(provider + " API 키가 올바르지 않습니다 (401).");
        if (m.contains("429")) return new AiUnavailableException(provider + " 요청 한도에 걸렸습니다 (429). 잠시 후 다시 시도하세요.");
        return new AiUnavailableException(provider + " 호출 실패: " + shorten(m));
    }

    /** 429·일시 오류를 만나면 기다렸다가 다시 부르는 횟수(첫 호출 제외)와 첫 대기(밀리초). 대기는 2배씩 늘고 조금씩 흔들린다 */
    static final int MAX_RETRIES = 3;
    static final long BACKOFF_MILLIS = 2000;

    /** 429·과부하·일시 오류는 다시 부르고, 그래도 안 되면 AiUnavailableException 으로 바꾼다. */
    static ChatResponse call(String provider, Supplier<ChatResponse> call) {
        return call(provider, call, SpringAi::sleep);
    }

    static ChatResponse call(String provider, Supplier<ChatResponse> call, java.util.function.LongConsumer sleeper) {
        for (int attempt = 0; ; attempt++) {
            try {
                return once(provider, call);
            } catch (RuntimeException e) {
                if (attempt >= MAX_RETRIES || !retryable(e)) throw convert(provider, e);
                long wait = BACKOFF_MILLIS << attempt;
                sleeper.accept(wait + java.util.concurrent.ThreadLocalRandom.current().nextLong(wait / 4 + 1));
            }
        }
    }

    /** 계정 크레딧·결제 한도 소진(OpenAI 429 insufficient_quota, Anthropic 400 credit balance too low). 기다려도 풀리지 않아 다시 부르지 않는다 */
    public static boolean creditExhausted(String message) {
        if (message == null) return false;
        String m = message.toLowerCase();
        return m.contains("insufficient_quota") || m.contains("billing hard limit") || m.contains("no credits remaining")
                || m.contains("credit balance is too low");
    }

    public static String creditMessage(String provider) {
        return provider + " AI 크레딧이 부족합니다. 관리자가 " + provider + " 결제 설정에서 크레딧을 충전한 뒤 다시 시도하세요.";
    }

    /** 다시 불러 볼 만한 오류: 일시 오류(TransientAiException), 429, 과부하(529·overloaded), 5xx. 크레딧 부족은 빼다 */
    static boolean retryable(RuntimeException e) {
        if (creditExhausted(String.valueOf(e.getMessage()))) return false;
        if (e instanceof TransientAiException) return true;
        if (!(e instanceof NonTransientAiException)) return false;
        String m = e.getMessage() == null ? "null" : e.getMessage();
        return m.contains("429") || m.contains("529") || m.toLowerCase().contains("overloaded") || m.contains("rate limit")
                || m.contains(" 500") || m.contains(" 502") || m.contains(" 503") || m.contains(" 504");
    }

    private static ChatResponse once(String provider, Supplier<ChatResponse> call) {
        return measured(provider, call, System.nanoTime());
    }

    private static RuntimeException convert(String provider, RuntimeException e) {
        if ((e instanceof NonTransientAiException || e instanceof TransientAiException) && creditExhausted(String.valueOf(e.getMessage()))) {
            return new AiUnavailableException(creditMessage(provider));
        }
        if (e instanceof NonTransientAiException) {
            String m = e.getMessage() == null ? "null" : e.getMessage();
            if (m.contains("401")) return new AiUnavailableException(provider + " API 키가 올바르지 않습니다 (401).");
            if (m.contains("429")) return new AiUnavailableException(provider + " 요청 한도에 걸렸습니다 (429). 잠시 후 다시 시도하세요.");
            return new AiUnavailableException(provider + " 호출 실패: " + shorten(m));
        }
        if (e instanceof TransientAiException) {
            String m = e.getMessage() == null ? "null" : e.getMessage();
            if (m.contains("429")) return new AiUnavailableException(provider + " 요청 한도에 걸렸습니다 (429). 잠시 후 다시 시도하세요.");
            return new AiUnavailableException(provider + " 호출 실패(일시 오류): " + shorten(m));
        }
        return e;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new AiUnavailableException("호출을 기다리다 중단됐습니다.");
        }
    }

    /**
     * 답변 본문. Claude 최신 모델은 생각(thinking) 블록을 먼저 보내는데, Spring AI 1.1 은 블록마다 결과(Generation)를 하나씩 만든다.
     * 생각 블록은 글이 비어 있으므로(표시 생략이 기본) 글이 있는 마지막 결과를 쓴다.
     */
    @SuppressWarnings("ConstantValue")
    static String text(ChatResponse res) {
        Generation g = answer(res);
        if (g == null || g.getOutput() == null || g.getOutput().getText() == null) return "";
        return g.getOutput().getText();
    }

    @SuppressWarnings("ConstantValue")
    static String finishReason(ChatResponse res) {
        Generation g = answer(res);
        if (g == null || g.getMetadata() == null) return "none";
        String f = g.getMetadata().getFinishReason();
        return f == null ? "none" : f.toLowerCase();
    }

    @SuppressWarnings("ConstantValue")
    private static Generation answer(ChatResponse res) {
        List<Generation> all = res.getResults();
        if (all == null || all.isEmpty()) return null;
        for (int i = all.size() - 1; i >= 0; i--) {
            Generation g = all.get(i);
            if (g.getOutput() != null && g.getOutput().getText() != null && !g.getOutput().getText().isBlank()) return g;
        }
        return all.getLast();
    }

    static long n(Integer v) {
        return v == null ? 0 : v;
    }

    private static String shorten(String s) {
        return s.length() > 400 ? s.substring(0, 400) + "..." : s;
    }
}
