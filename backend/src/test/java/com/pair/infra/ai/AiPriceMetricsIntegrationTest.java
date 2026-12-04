package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.pair.global.config.ExamIntegrationTest;

import io.micrometer.core.instrument.MeterRegistry;

/** application.yml 의 단가표가 실제 스프링에서 지표로 나가는지(점이 든 모델 이름 키 "[gpt-6.1-terra]" 포함) */
class AiPriceMetricsIntegrationTest extends ExamIntegrationTest {

    @Autowired MeterRegistry registry;

    @Test
    void configuredPricesAreExportedUnderTheModelNames() {
        assertThat(registry.get(AiPriceMetrics.NAME).tag("model", "gpt-6.1-terra").tag("direction", "in").gauge().value()).isEqualTo(1.0);
        assertThat(registry.get(AiPriceMetrics.NAME).tag("model", "gpt-6.1-terra").tag("direction", "out").gauge().value()).isEqualTo(5.0);
        assertThat(registry.get(AiPriceMetrics.NAME).tag("model", "claude-sonnet-5-5").tag("direction", "in").gauge().value()).isEqualTo(2.0);
        // 설정에 적은 모델마다 입력·출력 두 줄
        assertThat(registry.find(AiPriceMetrics.NAME).gauges()).hasSizeGreaterThanOrEqualTo(10);
    }
}
