package com.pair.domain.attempt.exception;

import com.pair.global.error.BadRequestException;

/** 응시나 제안의 지금 상태에서는 할 수 없는 요청(이미 적용, 이미 제출, 이미 채점 중, 단계가 맞지 않음 등) */
public class AttemptStateException extends BadRequestException {

    public AttemptStateException(String message) {
        super("ATTEMPT_STATE_INVALID", message);
    }
}
