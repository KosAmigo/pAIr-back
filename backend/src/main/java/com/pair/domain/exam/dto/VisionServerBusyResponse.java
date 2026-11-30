package com.pair.domain.exam.dto;

/** 끄기가 응시자 때문에 거절됐을 때(409)의 본문 */
public record VisionServerBusyResponse(String code, long activeParticipants) {
    public static final String ACTIVE_PARTICIPANTS = "ACTIVE_PARTICIPANTS";

    public static VisionServerBusyResponse of(long activeParticipants) {
        return new VisionServerBusyResponse(ACTIVE_PARTICIPANTS, activeParticipants);
    }
}
