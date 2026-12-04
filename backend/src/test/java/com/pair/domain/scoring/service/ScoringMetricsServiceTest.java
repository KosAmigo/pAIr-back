package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** 운영 채점 엇갈림 지표: 판정한 체크 수, 엇갈린 체크 수, 한 건의 비율 */
class ScoringMetricsServiceTest {

    @Test
    void 판정한_체크와_엇갈린_체크를_채점_방식과_직군별로_센다() {
        var registry = new SimpleMeterRegistry();
        var metrics = new ScoringMetricsService(registry);
        metrics.record("additive", "dev", 20, 5);
        metrics.record("additive", "dev", 10, 1);
        metrics.record("deduct", "biz", 10, 0);

        assertThat(registry.get("pair_scoring_checks_total").tag("scheme", "additive").tag("job", "dev").counter().count()).isEqualTo(30);
        assertThat(registry.get("pair_scoring_split_checks_total").tag("scheme", "additive").tag("job", "dev").counter().count()).isEqualTo(6);
        var ratio = registry.get("pair_scoring_split_ratio").tag("scheme", "additive").tag("job", "dev").summary();
        assertThat(ratio.count()).isEqualTo(2);
        assertThat(ratio.totalAmount()).isEqualTo(0.25 + 0.1);
    }

    @Test
    void 판정한_체크가_없으면_남기지_않는다() {
        var registry = new SimpleMeterRegistry();
        new ScoringMetricsService(registry).record("deduct", "dev", 0, 0);
        assertThat(registry.getMeters()).isEmpty();
    }
}
