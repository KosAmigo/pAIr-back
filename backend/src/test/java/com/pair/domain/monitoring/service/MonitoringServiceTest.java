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

import com.pair.domain.exam.dto.VisionServerStatusResponse;
import com.pair.domain.exam.dto.VisionServerStatusResponse.State;
import com.pair.domain.exam.service.AutoSubmitService;
import com.pair.domain.exam.service.LiveSessionGateService;
import com.pair.domain.exam.service.VisionRelayService;
import com.pair.domain.exam.service.VisionServerService;
import com.pair.domain.monitoring.dto.MonitoringResponse;
import com.pair.domain.monitoring.dto.MonitoringResponse.Range;

import io.micrometer.core.instrument.Counter;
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
    VisionServerService vision = mock(VisionServerService.class);
    AutoSubmitService autoSubmit = mock(AutoSubmitService.class);
    MonitoringService service;

    @BeforeEach
    void setUp() {
        when(gate.gate(0)).thenReturn(new LiveSessionGateService.Gate(2, 1, 0, true, 0));
        when(vision.status()).thenReturn(new VisionServerStatusResponse(State.READY, null, null, 600, 0.69, 0.12, "RTX 4090", 7, null, null));
        service = new MonitoringService(meters, gate, vision, autoSubmit, clock);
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
    @DisplayName("10초 기록은 1시간(360점)까지만 두고, 구간별로 최근 점만 돌려준다")
    void keepsLastHourAndSlicesByRange() {
        sampleTimes(400);
        assertThat(service.snapshot(Range.H1).history()).hasSize(MonitoringService.MAX_RAW);
        assertThat(service.snapshot(Range.M30).history()).hasSize(180);
        assertThat(service.snapshot(Range.M10).history()).hasSize(60);
        assertThat(service.snapshot().history()).hasSize(60);
    }

    @Test
    @DisplayName("24시간 구간은 1분 평균을 5분씩 묶는다: 10초 기록 6개가 1분, 1분 5개가 한 점")
    void dayRangeAveragesFiveMinutes() {
        sampleTimes(6 * 12);   // 12분 -> 1분 기록 12개 -> 5분 묶음 3개(5,5,2)
        assertThat(service.snapshot(Range.H24).history()).hasSize(3);
    }

    @Test
    @DisplayName("알 수 없는 구간 코드는 null, 비어 있으면 10분")
    void rangeParsing() {
        assertThat(Range.of(null)).isEqualTo(Range.M10);
        assertThat(Range.of("")).isEqualTo(Range.M10);
        assertThat(Range.of("30m")).isEqualTo(Range.M30);
        assertThat(Range.of("1h")).isEqualTo(Range.H1);
        assertThat(Range.of("24h")).isEqualTo(Range.H24);
        assertThat(Range.of("7d")).isNull();
    }

    @Test
    @DisplayName("AI 사용량: 호출·오류·토큰·평균 시간·용도별, 단가가 있는 모델만 비용")
    void aiUsage() {
        Timer.builder("pair_ai_call_seconds").tag("provider", "chat").tag("model", "m1").tag("outcome", "ok").register(meters).record(Duration.ofMillis(200));
        Timer.builder("pair_ai_call_seconds").tag("provider", "chat").tag("model", "m1").tag("outcome", "error").register(meters).record(Duration.ofMillis(400));
        Counter.builder("pair_ai_tokens_total").tag("provider", "chat").tag("model", "m1").tag("direction", "in").register(meters).increment(1_000_000);
        Counter.builder("pair_ai_tokens_total").tag("provider", "chat").tag("model", "m1").tag("direction", "out").register(meters).increment(500_000);
        Counter.builder("pair_ai_tokens_total").tag("provider", "grade").tag("model", "nop").tag("direction", "in").register(meters).increment(10);
        Gauge.builder("pair_ai_price_usd_per_million_tokens", () -> 2.0).tag("model", "m1").tag("direction", "in").register(meters);
        Gauge.builder("pair_ai_price_usd_per_million_tokens", () -> 10.0).tag("model", "m1").tag("direction", "out").register(meters);

        var ai = service.snapshot().ai();
        assertThat(ai.calls()).isEqualTo(2);
        assertThat(ai.errors()).isEqualTo(1);
        assertThat(ai.tokensIn()).isEqualTo(1_000_010);
        assertThat(ai.tokensOut()).isEqualTo(500_000);
        assertThat(ai.avgMs()).isEqualTo(300.0);
        assertThat(ai.costUsd()).isEqualTo(7.0);
        assertThat(ai.unpricedTokens()).isEqualTo(10);
        assertThat(ai.byProvider()).extracting(u -> u.provider()).containsExactly("chat", "grade");
    }

    @Test
    @DisplayName("AI 지표가 없으면 0, 비용은 null")
    void aiEmpty() {
        var ai = service.snapshot().ai();
        assertThat(ai.calls()).isZero();
        assertThat(ai.costUsd()).isNull();
        assertThat(ai.byProvider()).isEmpty();
    }

    @Test
    @DisplayName("분당 AI 토큰은 직전 점 이후 늘어난 만큼")
    void aiTokensPerMinute() {
        var c = Counter.builder("pair_ai_tokens_total").tag("provider", "chat").tag("model", "m1").tag("direction", "in").register(meters);
        service.sample();
        now.set(now.get().plusSeconds(10));
        c.increment(100);
        service.sample();
        assertThat(service.snapshot().history().get(1).aiTokensPerMin()).isEqualTo(600.0);
    }

    private void sampleTimes(int n) {
        for (int i = 0; i < n; i++) {
            service.sample();
            now.set(now.get().plusSeconds(10));
        }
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
        MonitoringService broken = new MonitoringService(meters, gate, vision, autoSubmit, new Clock() {
            @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { throw new IllegalStateException("clock"); }
        });
        broken.sampleOnScheduler();
    }

    @Test
    @DisplayName("추론 서버 상태와 시험 중 응시자 수를 담는다")
    void visionStatus() {
        var v = service.snapshot().exam().vision();
        assertThat(v.state()).isEqualTo("READY");
        assertThat(v.gpuName()).isEqualTo("RTX 4090");
        assertThat(v.activeParticipants()).isEqualTo(7);
    }

    @Test
    @DisplayName("추론 서버 상태를 읽다 실패하면 그 항목만 null, 나머지는 정상")
    void visionFailureIsIsolated() {
        when(vision.status()).thenThrow(new IllegalStateException("runpod"));
        var exam = service.snapshot().exam();
        assertThat(exam.vision()).isNull();
        assertThat(exam.autoSubmit()).isNotNull();
    }

    @Test
    @DisplayName("감독 사진: 넘긴·실패·버린 수와 버린 비율, 넘기는 시간, 초당 처리량")
    void frames() {
        counter(VisionRelayService.FRAMES_METRIC, "sent", 90);
        counter(VisionRelayService.FRAMES_METRIC, "failed", 4);
        counter(VisionRelayService.FRAMES_METRIC, "dropped", 6);
        Timer.builder(VisionRelayService.SEND_METRIC).register(meters).record(Duration.ofMillis(10));
        Timer.builder(VisionRelayService.SEND_METRIC).register(meters).record(Duration.ofMillis(30));
        service.sample();
        now.set(now.get().plusSeconds(10));
        counter(VisionRelayService.FRAMES_METRIC, "sent", 50);
        service.sample();

        var r = service.snapshot();
        assertThat(r.exam().frames().sent()).isEqualTo(140);
        assertThat(r.exam().frames().droppedPercent()).isEqualTo(4.0);
        assertThat(r.exam().frames().sendAvgMs()).isEqualTo(20.0);
        assertThat(r.exam().frames().sendMaxMs()).isEqualTo(30.0);
        assertThat(r.history().get(1).framesPerSec()).isEqualTo(5.0);
    }

    @Test
    @DisplayName("자동 제출: 제출·실패 인원, 재시도 중 회차, 처리 지연 평균·최대")
    void autoSubmit() {
        counter(AutoSubmitService.COUNT_METRIC, "submitted", 12);
        counter(AutoSubmitService.COUNT_METRIC, "failed", 1);
        Timer.builder(AutoSubmitService.LAG_METRIC).register(meters).record(Duration.ofMillis(2000));
        Timer.builder(AutoSubmitService.LAG_METRIC).register(meters).record(Duration.ofMillis(4000));
        when(autoSubmit.retryingSessions()).thenReturn(1);

        var a = service.snapshot().exam().autoSubmit();
        assertThat(a.submitted()).isEqualTo(12);
        assertThat(a.failed()).isEqualTo(1);
        assertThat(a.closedSessions()).isEqualTo(2);
        assertThat(a.retryingSessions()).isEqualTo(1);
        assertThat(a.avgLagMs()).isEqualTo(3000.0);
        assertThat(a.maxLagMs()).isEqualTo(4000.0);
    }

    @Test
    @DisplayName("시험 지표가 아직 없으면 모두 0")
    void examEmpty() {
        var e = service.snapshot().exam();
        assertThat(e.frames().sent()).isZero();
        assertThat(e.frames().droppedPercent()).isZero();
        assertThat(e.autoSubmit().closedSessions()).isZero();
    }

    private void counter(String name, String result, int times) {
        Counter c = Counter.builder(name).tag("result", result).register(meters);
        c.increment(times);
    }
}
