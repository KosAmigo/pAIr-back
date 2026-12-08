package com.pair.domain.exam.exception;

import com.pair.global.error.BadRequestException;

/** 대상자의 지금 상태(입장, 시작, 제출, 링크 만료)가 요청과 맞지 않는다. 상태는 400 그대로 둔다 */
public class ExamParticipantStateException extends BadRequestException {

    public ExamParticipantStateException(String message) {
        super("EXAM_PARTICIPANT_STATE_INVALID", message);
    }
}
