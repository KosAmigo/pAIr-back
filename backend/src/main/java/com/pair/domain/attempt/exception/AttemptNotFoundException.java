package com.pair.domain.attempt.exception;

import com.pair.global.error.NotFoundException;

/** 없거나 내 것이 아닌 응시(남의 응시는 존재를 숨기려고 같은 오류로 돌려준다) */
public class AttemptNotFoundException extends NotFoundException {

    public AttemptNotFoundException(String message) {
        super("ATTEMPT_NOT_FOUND", message);
    }
}
