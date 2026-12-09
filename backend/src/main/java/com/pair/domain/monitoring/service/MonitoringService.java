package com.pair.domain.monitoring.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.springframework.lang.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.pair.domain.exam.dto.VisionServerStatusResponse;
import com.pair.domain.exam.service.AutoSubmitService;
import com.pair.domain.exam.service.LiveSessionGateService;
import com.pair.domain.exam.service.VisionRelayService;
import com.pair.domain.exam.service.VisionServerService;
import com.pair.domain.monitoring.dto.MonitoringResponse.AutoSubmit;
import com.pair.domain.monitoring.dto.MonitoringResponse.Exam;
import com.pair.domain.monitoring.dto.MonitoringResponse.Frames;
import com.pair.domain.monitoring.dto.MonitoringResponse.Vision;
import com.pair.domain.monitoring.dto.MonitoringResponse;
import com.pair.domain.monitoring.dto.MonitoringResponse.Current;
import com.pair.domain.monitoring.dto.MonitoringResponse.Live;
import com.pair.domain.monitoring.dto.MonitoringResponse.Point;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;

/**
 * 관리자 콘솔 "서버 현황": 이 서버 프로세스의 Micrometer 지표를 10초마다 읽어 최근 15분만 메모리에 둔다.
 * Prometheus 가 없어도(개발 환경) 보이고, 운영에서는 Prometheus 가 같은 지표를 읽는다. 기록은 재시작하면 사라진다.
 * 블루·그린 두 서버가 같이 떠 있으면 요청을 받은 서버의 기록이 보인다.
 */
@Service
@Slf4j
public class MonitoringService {

    static final Duration INTERVAL = Duration.ofSeconds(10);
    static final int MAX_POINTS = 90;
    private static final double MB = 1024.0 * 1024.0;

    private final MeterRegistry meters;
    private final LiveSessionGateService liveGate;
    private final VisionServerService visionServer;
    private final AutoSubmitService autoSubmit;
    private final Clock clock;

    private final Deque<Point> history = new ArrayDeque<>();
    private Totals lastTotals;
    private Instant lastAt;

    public MonitoringService(MeterRegistry meters, LiveSessionGateService liveGate, VisionServerService visionServer,
            AutoSubmitService autoSubmit, Clock clock) {
        this.meters = meters;
        this.liveGate = liveGate;
        this.visionServer = visionServer;
        this.autoSubmit = autoSubmit;
        this.clock = clock;
    }

    /** 요청 누적 합계(전체, 5xx) */
    record Totals(long requests, long errors, double totalMillis, long frames) {}

    @Scheduled(fixedRate = 10_000, initialDelay = 1_000)
    void sampleOnScheduler() {
        try {
            sample();
        } catch (RuntimeException e) {
            log.warn("서버 현황 지표를 읽지 못했습니다: {}", e.getMessage());
        }
    }

    /** 한 점을 읽어 기록에 더한다. 처음 한 번은 비교할 직전 값이 없어 요청 수를 0으로 둔다 */
    synchronized void sample() {
        Instant now = clock.instant();
        Totals totals = readTotals();
        double heap = heapUsedMb();
        double cpu = cpuPercent();
        int dbActive = (int) gaugeSum("hikaricp.connections.active");

        double seconds = lastAt == null ? 0 : Math.max(0.001, Duration.between(lastAt, now).toMillis() / 1000.0);
        long dReq = lastTotals == null ? 0 : Math.max(0, totals.requests() - lastTotals.requests());
        long dErr = lastTotals == null ? 0 : Math.max(0, totals.errors() - lastTotals.errors());
        long dFrames = lastTotals == null ? 0 : Math.max(0, totals.frames() - lastTotals.frames());
        double dMs = lastTotals == null ? 0 : Math.max(0, totals.totalMillis() - lastTotals.totalMillis());

        history.addLast(new Point(now,
                seconds == 0 ? 0 : round(dReq / seconds),
                seconds == 0 ? 0 : round(dErr / seconds),
                dReq == 0 ? 0 : round(dMs / dReq),
                round(heap), round(cpu), dbActive,
                seconds == 0 ? 0 : round(dFrames / seconds)));
        while (history.size() > MAX_POINTS) history.removeFirst();
        lastTotals = totals;
        lastAt = now;
    }

    public synchronized MonitoringResponse snapshot() {
        if (history.isEmpty()) sample();
        LiveSessionGateService.Gate gate = liveGate.gate(0);
        Current current = new Current(
                round(heapUsedMb()),
                round(gaugeSum("jvm.memory.max", "area", "heap") / MB),
                round(cpuPercent()),
                (int) gaugeSum("hikaricp.connections.active"),
                (int) gaugeSum("hikaricp.connections.pending"),
                (int) gaugeSum("hikaricp.connections.max"),
                optionalInt("pair_grading_pending"),
                optionalInt("pair_sandbox_running"),
                optionalFlag("pair_scoring_queue_up"));
        Live live = new Live(gate.live(), gate.serverVision());
        Exam exam = exam();
        return new MonitoringResponse(clock.instant(), (long) gaugeSum("process.uptime"), current, live, exam,
                MonitoringHealthService.evaluate(current, exam, live), List.copyOf(new ArrayList<>(history)));
    }

    private Exam exam() {
        long sent = count(VisionRelayService.FRAMES_METRIC, "sent");
        long failed = count(VisionRelayService.FRAMES_METRIC, "failed");
        long dropped = count(VisionRelayService.FRAMES_METRIC, "dropped");
        long all = sent + failed + dropped;
        Timer send = meters.find(VisionRelayService.SEND_METRIC).timer();
        Timer lag = meters.find(AutoSubmitService.LAG_METRIC).timer();
        return new Exam(
                vision(),
                new AutoSubmit(lag == null ? 0 : lag.count(), count(AutoSubmitService.COUNT_METRIC, "submitted"),
                        count(AutoSubmitService.COUNT_METRIC, "failed"), autoSubmit.retryingSessions(),
                        lag == null ? 0 : round(lag.mean(TimeUnit.MILLISECONDS)), lag == null ? 0 : round(lag.max(TimeUnit.MILLISECONDS))),
                new Frames(sent, failed, dropped, all == 0 ? 0 : round(dropped * 100.0 / all),
                        send == null ? 0 : round(send.mean(TimeUnit.MILLISECONDS)), send == null ? 0 : round(send.max(TimeUnit.MILLISECONDS))));
    }

    /** 추론 서버 상태. RunPod 상태 조회는 서비스 안에서 잠깐 들고 있는 값을 쓴다. 읽지 못하면 null */
    @Nullable
    private Vision vision() {
        try {
            VisionServerStatusResponse s = visionServer.status();
            return new Vision(s.state().name(), s.gpuName(), s.uptimeSeconds(), s.costUsd(), s.activeParticipants());
        } catch (RuntimeException e) {
            log.warn("추론 서버 상태를 읽지 못했습니다: {}", e.getMessage());
            return null;
        }
    }

    private long count(String name, String result) {
        Counter c = meters.find(name).tag("result", result).counter();
        return c == null ? 0 : (long) c.count();
    }

    private Totals readTotals() {
        long requests = 0;
        long errors = 0;
        double millis = 0;
        for (Timer t : meters.find("http.server.requests").timers()) {
            long count = t.count();
            requests += count;
            millis += t.totalTime(TimeUnit.MILLISECONDS);
            String status = t.getId().getTag("status");
            if (status != null && status.startsWith("5")) errors += count;
        }
        return new Totals(requests, errors, millis, count(VisionRelayService.FRAMES_METRIC, "sent"));
    }

    private double heapUsedMb() {
        return gaugeSum("jvm.memory.used", "area", "heap") / MB;
    }

    /** 이 프로세스가 쓰는 CPU 를 0~100 으로 */
    private double cpuPercent() {
        return gaugeSum("process.cpu.usage") * 100;
    }

    private double gaugeSum(String name) {
        double sum = 0;
        for (Gauge g : meters.find(name).gauges()) sum += finite(g.value());
        return sum;
    }

    private double gaugeSum(String name, String tag, String value) {
        double sum = 0;
        for (Gauge g : meters.find(name).tag(tag, value).gauges()) sum += finite(g.value());
        return sum;
    }

    @Nullable
    private Integer optionalInt(String name) {
        Gauge g = meters.find(name).gauge();
        return g == null || !Double.isFinite(g.value()) ? null : (int) g.value();
    }

    @Nullable
    private Boolean optionalFlag(String name) {
        Integer v = optionalInt(name);
        return v == null ? null : v > 0;
    }

    private static double finite(double v) {
        return Double.isFinite(v) ? v : 0;
    }

    private static double round(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
