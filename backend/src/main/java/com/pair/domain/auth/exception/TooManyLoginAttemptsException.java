package com.pair.domain.auth.exception;

import com.pair.global.error.TooManyRequestsException;

/** 로그인 실패가 너무 많을 때(pair.auth.login-limit). 429 와 Retry-After 로 돌려준다 */
public class TooManyLoginAttemptsException extends TooManyRequestsException {

    public TooManyLoginAttemptsException(long retryAfterSeconds) {
        super("TOO_MANY_LOGIN_ATTEMPTS", "로그인 시도가 너무 많습니다. " + waitText(retryAfterSeconds) + " 뒤에 다시 시도해 주세요.", retryAfterSeconds);
    }
}
