package com.pair.domain.exam.dto;

import java.time.Instant;

/** 추론 서버(RunPod Pod) 콘솔 상태. 필드는 프론트와 정한 공통 계약 그대로다. 비밀은 어디에도 없다 */
public record VisionServerStatusResponse(
        State state,
        String errorReason,
        Instant startedAt,
        long uptimeSeconds,
        Double costPerHourUsd,
        Double costUsd,
        String gpuName,
        long activeParticipants,
        Instant idleSince,
        Instant autoStopAt) {

    public enum State { OFF, STARTING, READY, STOPPING, ERROR }
}
