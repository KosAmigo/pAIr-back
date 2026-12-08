package com.pair.domain.attempt.exception;

import com.pair.global.error.TooManyRequestsException;

/** 같은 응시를 너무 많이 채점했을 때(pair.rescore.max-per-day). 429 로 돌려준다 */
public class TooManyRescoresException extends TooManyRequestsException {
    public TooManyRescoresException(String message) {
        super("TOO_MANY_RESCORES", message);
    }
}
