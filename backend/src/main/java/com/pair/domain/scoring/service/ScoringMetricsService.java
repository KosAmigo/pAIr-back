package com.pair.domain.scoring.service;

import org.springframework.stereotype.Service;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import lombok.RequiredArgsConstructor;

/**
 * 운영 채점의 모델 간 엇갈림 지표. 판정 체크마다 호출들의 판정이 엇갈렸는지(SPLIT) 세어 둔다.
 * <ul>
 *   <li>{@code pair_scoring_checks_total}: 판정한 체크 수 (태그 job)</li>
 *   <li>{@code pair_scoring_split_checks_total}: 그중 엇갈린 체크 수</li>
 *   <li>{@code pair_scoring_split_ratio}: 채점 한 건의 엇갈림 비율 분포 (0~1)</li>
 * </ul>
 * 경보는 앞의 두 카운터의 비율로 건다(monitoring/alerts.yml ScoringSplitHigh).
 * job 은 dev 또는 biz.
 *
 * <p>그 밖에 {@code pair_scoring_batch_total}, {@code pair_scoring_batch_seconds}(태그 outcome),
 * {@code pair_scoring_vendor_missing_total}(태그 vendor)도 여기서 센다(경보 ScoringBatchFallbackHigh, ScoringVendorMissing).
 */
@Service
@RequiredArgsConstructor
public class ScoringMetricsService {

    private final MeterRegistry registry;

    /** 채점 한 건의 결과를 남긴다. judged 가 0이면(판정한 체크가 없음) 남기지 않는다 */
    public void record(String job, long judged, long split) {
        if (judged <= 0) return;
        registry.counter("pair_scoring_checks_total", "job", job).increment(judged);
        registry.counter("pair_scoring_split_checks_total", "job", job).increment(split);
        DistributionSummary.builder("pair_scoring_split_ratio")
                .description("채점 한 건에서 판정이 엇갈린 체크의 비율")
                .tags("job", job)
                .register(registry)
                .record((double) split / judged);
    }

    /**
     * 실전 배치 채점 작업 하나가 끝났을 때. outcome: batch(배치로 끝남) | fallback(마감을 넘겨 남은 호출을 바로 호출로 채움) |
     * live(배치가 계속 실패해 통째로 바로 채점) | failed(바로 채점도 실패). seconds 는 접수부터 끝까지.
     */
    public void batchFinished(String outcome, java.time.Duration elapsed) {
        registry.counter("pair_scoring_batch_total", "outcome", outcome).increment();
        Timer.builder("pair_scoring_batch_seconds")
                .description("실전 배치 채점 접수부터 끝까지 걸린 시간")
                .tags("outcome", outcome)
                .register(registry)
                .record(elapsed);
    }

    /** 한쪽 회사 호출이 실패해 남은 회사 표로 판정한 채점 한 건. vendor: claude | openai, 전부 실패하면 all */
    public void vendorMissing(String vendor) {
        registry.counter("pair_scoring_vendor_missing_total", "vendor", vendor).increment();
    }
}
