package com.pair.domain.exam.exception;

import com.pair.global.error.BadRequestException;

/** 회차의 지금 단계(시작 전, 진행 중, 종료, 취소, 감독 사용 여부)가 요청과 맞지 않는다. 상태는 400 그대로 둔다 */
public class ExamSessionStateException extends BadRequestException {

    public ExamSessionStateException(String message) {
        super("EXAM_SESSION_STATE_INVALID", message);
    }
}
