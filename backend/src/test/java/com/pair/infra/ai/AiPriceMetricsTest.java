package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

import com.pair.global.config.PairProperties;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** 설정의 단가표가 모델·방향별 지표로 나가는지 */
class AiPriceMetricsTest {

    private static PairProperties props(Map<String, PairProperties.Price> pricing) {
        return new PairProperties(null, null, null, null, null, null, pricing);
    }

    @Test
    void exportsInputAndOutputPricePerModel() {
        var registry = new SimpleMeterRegistry();
        new AiPriceMetrics(props(Map.of(
                "gpt-6.1-terra", new PairProperties.Price(1.0, 5.0),
                "claude-haiku-5-5", new PairProperties.Price(0.10, 0.50)))).bindTo(registry);

        assertThat(registry.get(AiPriceMetrics.NAME).tag("model", "gpt-6.1-terra").tag("direction", "in").gauge().value()).isEqualTo(1.0);
        assertThat(registry.get(AiPriceMetrics.NAME).tag("model", "gpt-6.1-terra").tag("direction", "out").gauge().value()).isEqualTo(5.0);
        assertThat(registry.get(AiPriceMetrics.NAME).tag("model", "claude-haiku-5-5").tag("direction", "out").gauge().value()).isEqualTo(0.50);
        assertThat(registry.find(AiPriceMetrics.NAME).gauges()).hasSize(4);
    }

    @Test
    void noPricingMeansNoMetrics() {
        var registry = new SimpleMeterRegistry();
        new AiPriceMetrics(props(null)).bindTo(registry);
        assertThat(registry.find(AiPriceMetrics.NAME).gauges()).isEmpty();
    }

    @Test
    void directionLabelsMatchTokenCounters() {
        // 단가 지표의 direction 값은 토큰 지표(AiMetrics.tokens)의 in·out 과 같아야 Grafana 에서 곱할 수 있다
        var registry = new SimpleMeterRegistry();
        io.micrometer.core.instrument.Metrics.addRegistry(registry);
        try {
            AiMetrics.tokens("OpenAI", "gpt-6.1-terra", 10, 5);
            assertThat(registry.get("pair_ai_tokens_total").tag("model", "gpt-6.1-terra").counters())
                    .extracting(c -> c.getId().getTag("direction")).containsExactlyInAnyOrder("in", "out");
        } finally {
            io.micrometer.core.instrument.Metrics.removeRegistry(registry);
        }
    }
}
