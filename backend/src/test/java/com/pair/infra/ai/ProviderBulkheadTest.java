package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.global.config.TaskGenProperties;

class ProviderBulkheadTest {

    private static final TaskGenProperties PROPS = new TaskGenProperties(null, null, "medium", 48000, null, null, null, null, null, null, null, null, null, "high");

    /** 호출마다 동시에 몇 개가 들어와 있는지 세고, 풀어 줄 때까지 붙잡아 두는 가짜 공급자 */
    static class Gated implements ModelClient.Backend {
        final AtomicInteger running = new AtomicInteger();
        final AtomicInteger peak = new AtomicInteger();
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public <T> ModelClient.Result<T> json(String model, String system, String cachedPrefix, String user, Class<T> type, int maxTokens, String effort) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ModelClient.TextResult text(String model, String system, String user, int maxTokens, String effort) {
            peak.accumulateAndGet(running.incrementAndGet(), Math::max);
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                running.decrementAndGet();
            }
            return new ModelClient.TextResult("ok", 1, 1, 0);
        }
    }

    @Test
    @DisplayName("공급자별 상한을 넘는 동시 호출은 자리가 날 때까지 기다리고, 상한을 넘어 동시에 들어가지 않는다")
    void callsBeyondTheLimitWaitForAFreeSlot() throws Exception {
        var openai = new Gated();
        var gate = new ProviderBulkhead("OpenAI", 2, Duration.ofSeconds(10));
        var client = new ModelClient(PROPS, openai, new Gated(), gate, ProviderBulkhead.UNLIMITED);

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 6; i++) results.add(pool.submit(() -> client.text("gpt-6.2-sol", "s", "u", 100, null).text()));
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (openai.running.get() < 2 && System.nanoTime() < until) Thread.sleep(10);
            Thread.sleep(200);
            assertThat(openai.running.get()).isEqualTo(2);
            assertThat(gate.available()).isZero();
            openai.release.countDown();
            for (Future<String> f : results) assertThat(f.get(10, TimeUnit.SECONDS)).isEqualTo("ok");
        }

        assertThat(openai.peak.get()).isEqualTo(2);
        assertThat(gate.available()).isEqualTo(2);
    }

    @Test
    @DisplayName("한 공급자가 꽉 차도 다른 공급자 호출은 막히지 않는다")
    void vendorsHaveSeparateLimits() throws Exception {
        var openai = new Gated();
        var anthropic = new Gated();
        anthropic.release.countDown();
        var client = new ModelClient(PROPS, openai, anthropic, new ProviderBulkhead("OpenAI", 1, Duration.ofSeconds(10)), new ProviderBulkhead("Anthropic", 1, Duration.ofSeconds(10)));

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<String> blocked = pool.submit(() -> client.text("gpt-6.2-sol", "s", "u", 100, null).text());
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (openai.running.get() < 1 && System.nanoTime() < until) Thread.sleep(10);

            assertThat(client.text("claude-sonnet-5-5", "s", "u", 100, null).text()).isEqualTo("ok");

            openai.release.countDown();
            assertThat(blocked.get(10, TimeUnit.SECONDS)).isEqualTo("ok");
        }
    }

    @Test
    @DisplayName("기다리는 시간 안에 자리가 안 나면 호출하지 않고 실패한다")
    void failsWhenNoSlotFreesUp() throws Exception {
        var openai = new Gated();
        var client = new ModelClient(PROPS, openai, new Gated(), new ProviderBulkhead("OpenAI", 1, Duration.ofMillis(200)), ProviderBulkhead.UNLIMITED);

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<String> holder = pool.submit(() -> client.text("gpt-6.2-sol", "s", "u", 100, null).text());
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (openai.running.get() < 1 && System.nanoTime() < until) Thread.sleep(10);

            assertThatThrownBy(() -> client.text("gpt-6.2-sol", "s", "u", 100, null)).isInstanceOf(AiUnavailableException.class).hasMessageContaining("동시 호출 상한");
            assertThat(openai.running.get()).isEqualTo(1);

            openai.release.countDown();
            holder.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("호출이 예외로 끝나도 자리를 돌려준다")
    void releasesTheSlotOnFailure() {
        var gate = new ProviderBulkhead("OpenAI", 1, Duration.ofMillis(200));

        assertThatThrownBy(() -> gate.call(() -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(gate.available()).isEqualTo(1);
    }
}
