package com.pair.domain.monitoring.dto;

import java.time.Instant;
import java.util.List;

import org.springframework.lang.Nullable;

/**
 * 관리자 콘솔 "서버 현황" 화면 데이터.
 * 서버가 자기 지표(Micrometer)를 10초마다 읽어 둔 최근 15분 기록과, 지금 값을 함께 준다.
 * 값을 읽지 못한 항목(채점 큐를 끈 개발 환경 등)은 null.
 */
public record MonitoringResponse(
        Instant sampledAt,
        long uptimeSeconds,
        Current current,
        Live live,
        List<Point> history) {

    /** 지금 값 */
    public record Current(
            double heapUsedMb,
            double heapMaxMb,
            double cpuPercent,
            int dbActive,
            int dbPending,
            int dbMax,
            @Nullable Integer gradingPending,
            @Nullable Integer sandboxRunning,
            @Nullable Boolean scoringQueueUp) {}

    /** 진행 중인 시험 */
    public record Live(long sessions, long serverVisionSessions) {}

    /** 10초 간격 한 점. 요청 수는 직전 점 이후 늘어난 만큼을 초당으로 바꾼 값 */
    public record Point(
            Instant at,
            double requestsPerSec,
            double errorsPerSec,
            double avgResponseMs,
            double heapUsedMb,
            double cpuPercent,
            int dbActive) {}
}
