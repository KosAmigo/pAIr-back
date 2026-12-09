package com.pair.domain.monitoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.exam.service.LiveSessionGateService;
import com.pair.domain.monitoring.dto.MonitoringResponse;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.core.instrument.Timer;

/** 서버 현황: 요청 수는 직전 점과의 차이로 초당 값을 만들고, 5xx 만 오류로 센다. 기록은 90점까지만 */
class MonitoringServiceTest {

    final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T00:00:00Z"));
    final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
    };
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    LiveSessionGateService gate = mock(LiveSessionGateService.class);
    MonitoringService service;

    @BeforeEach
    void setUp() {
        when(gate.gate(0)).thenReturn(new LiveSessionGateService.Gate(2, 1, 0, true, 0));
        service = new MonitoringService(meters, gate, clock);
    }

    private void request(String status, int times, long millis) {
        Timer t = Timer.builder("http.server.requests").tag("status", status).register(meters);
        for (int i = 0; i < times; i++) t.record(Duration.ofMillis(millis));
    }

    @Test
    @DisplayName("처음 한 점은 비교할 직전 값이 없어 요청 수 0")
    void firstPointIsZero() {
        request("200", 5, 10);
        service.sample();
        var p = service.snapshot().history().get(0);
        assertThat(p.requestsPerSec()).isZero();
        assertThat(p.avgResponseMs()).isZero();
    }

    @Test
    @DisplayName("10초 사이 늘어난 요청을 초당으로 바꾸고 5xx 만 오류로 센다")
    void rateAndErrors() {
        request("200", 10, 20);
        service.sample();
        now.set(now.get().plusSeconds(10));
        request("200", 40, 20);
        request("500", 10, 100);
        service.sample();

        var p = service.snapshot().history().get(1);
        assertThat(p.requestsPerSec()).isEqualTo(5.0);
        assertThat(p.errorsPerSec()).isEqualTo(1.0);
        assertThat(p.avgResponseMs()).isEqualTo(36.0);
    }

    @Test
    @DisplayName("기록은 90점까지만 두고 오래된 것부터 버린다")
    void keepsLast90() {
        for (int i = 0; i < 100; i++) {
            service.sample();
            now.set(now.get().plusSeconds(10));
        }
        assertThat(service.snapshot().history()).hasSize(MonitoringService.MAX_POINTS);
    }

    @Test
    @DisplayName("진행 중 회차 수와 선택 지표를 담고, 없는 지표는 null")
    void currentAndLive() {
        Gauge.builder("pair_grading_pending", () -> 3.0).register(meters);
        MonitoringResponse r = service.snapshot();
        assertThat(r.live().sessions()).isEqualTo(2);
        assertThat(r.live().serverVisionSessions()).isEqualTo(1);
        assertThat(r.current().gradingPending()).isEqualTo(3);
        assertThat(r.current().sandboxRunning()).isNull();
        assertThat(r.current().scoringQueueUp()).isNull();
    }

    @Test
    @DisplayName("지표를 읽다 실패해도 스케줄러는 예외를 밖으로 던지지 않는다")
    void schedulerSwallows() {
        MonitoringService broken = new MonitoringService(meters, gate, new Clock() {
            @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { throw new IllegalStateException("clock"); }
        });
        broken.sampleOnScheduler();
    }
}
