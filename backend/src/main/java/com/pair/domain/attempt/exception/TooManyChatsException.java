package com.pair.domain.attempt.exception;

import com.pair.global.error.TooManyRequestsException;

/** AI 채팅을 1분에 허용한 횟수보다 많이 보냄(1인 또는 서비스 전체). 429 와 Retry-After 로 돌려준다 */
public class TooManyChatsException extends TooManyRequestsException {

    public TooManyChatsException(String message, long retryAfterSeconds) {
        super("TOO_MANY_CHATS", message, retryAfterSeconds);
    }
}
