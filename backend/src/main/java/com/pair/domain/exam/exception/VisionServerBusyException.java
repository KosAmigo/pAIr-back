package com.pair.domain.exam.exception;

/** 서버 추론 회차에서 시험 중인 응시자가 있어 추론 서버를 끌 수 없다 (force 로만 끌 수 있다) */
public class VisionServerBusyException extends RuntimeException {
    private final long activeParticipants;

    public VisionServerBusyException(long activeParticipants) {
        super("시험 중인 응시자가 " + activeParticipants + "명 있습니다.");
        this.activeParticipants = activeParticipants;
    }

    public long activeParticipants() {
        return activeParticipants;
    }
}
