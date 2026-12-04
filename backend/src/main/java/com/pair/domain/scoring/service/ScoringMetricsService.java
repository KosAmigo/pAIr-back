package com.pair.domain.scoring.service;

import org.springframework.stereotype.Service;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;

import lombok.RequiredArgsConstructor;

/**
 * 운영 채점의 모델 간 엇갈림 지표. 판정 체크마다 호출들의 판정이 엇갈렸는지(SPLIT) 세어 둔다.
 * <ul>
 *   <li>{@code pair_scoring_checks_total}: 판정한 체크 수 (태그 scheme, job)</li>
 *   <li>{@code pair_scoring_split_checks_total}: 그중 엇갈린 체크 수</li>
 *   <li>{@code pair_scoring_split_ratio}: 채점 한 건의 엇갈림 비율 분포 (0~1)</li>
 * </ul>
 * 경보는 앞의 두 카운터의 비율로 건다(monitoring/alerts.yml ScoringSplitHigh).
 * scheme 은 deduct 또는 additive, job 은 dev 또는 biz.
 */
@Service
@RequiredArgsConstructor
public class ScoringMetricsService {

    private final MeterRegistry registry;

    /** 채점 한 건의 결과를 남긴다. judged 가 0이면(판정한 체크가 없음) 남기지 않는다 */
    public void record(String scheme, String job, long judged, long split) {
        if (judged <= 0) return;
        registry.counter("pair_scoring_checks_total", "scheme", scheme, "job", job).increment(judged);
        registry.counter("pair_scoring_split_checks_total", "scheme", scheme, "job", job).increment(split);
        DistributionSummary.builder("pair_scoring_split_ratio")
                .description("채점 한 건에서 판정이 엇갈린 체크의 비율")
                .tags("scheme", scheme, "job", job)
                .register(registry)
                .record((double) split / judged);
    }
}
