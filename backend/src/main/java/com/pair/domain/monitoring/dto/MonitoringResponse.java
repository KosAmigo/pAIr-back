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
        Exam exam,
        List<Health> health,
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

    /**
     * 실전 시험 지표. 추론 서버 상태를 읽지 못하면 vision 이 null.
     * 사진·자동 제출 값은 서버를 켠 뒤 쌓인 누적이다(재시작하면 0부터)
     */
    public record Exam(@Nullable Vision vision, AutoSubmit autoSubmit, Frames frames) {}

    public record Vision(String state, @Nullable String gpuName, long uptimeSeconds, @Nullable Double costUsd, long activeParticipants) {}

    /** 자동 제출. 지연은 유예(10초)가 끝난 때부터 회차를 닫기까지 */
    public record AutoSubmit(long closedSessions, long submitted, long failed, int retryingSessions, double avgLagMs, double maxLagMs) {}

    /** 감독 사진 중계: 추론 서버로 넘긴 사진 수와 넘기는 시간, 다음 사진에 덮여 버려진 수 */
    public record Frames(long sent, long failed, long dropped, double droppedPercent, double sendAvgMs, double sendMaxMs) {}

    /** 항목별 상태. 콘솔 상태 카드와 관리자 앱 알림이 같은 판단을 쓴다 */
    public record Health(String label, Level level, String detail) {
        public enum Level { OK, WARN, ALERT }
    }

    /** 10초 간격 한 점. 요청 수는 직전 점 이후 늘어난 만큼을 초당으로 바꾼 값 */
    public record Point(
            Instant at,
            double requestsPerSec,
            double errorsPerSec,
            double avgResponseMs,
            double heapUsedMb,
            double cpuPercent,
            int dbActive,
            double framesPerSec) {}
}
