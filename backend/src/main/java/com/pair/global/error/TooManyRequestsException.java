package com.pair.global.error;

import org.springframework.http.HttpStatus;

/**
 * 429: 호출이 너무 잦음. 기다릴 시간을 알면 Retry-After 로 돌려준다.
 * 한 IP 의 요청 제한(pair.ip-limit)은 이 클래스를 그대로 쓰고, 나머지 한도 초과는 도메인에서 상속한다.
 */
public class TooManyRequestsException extends BusinessException {

    private final Long retryAfterSeconds;

    public TooManyRequestsException(long retryAfterSeconds) {
        this("TOO_MANY_REQUESTS", "요청이 너무 많습니다. " + waitText(retryAfterSeconds) + " 뒤에 다시 시도해 주세요.", retryAfterSeconds);
    }

    /** 기다릴 시간을 알 수 없을 때(Retry-After 없음) */
    public TooManyRequestsException(String code, String message) {
        this(code, message, null);
    }

    public TooManyRequestsException(String code, String message, Long retryAfterSeconds) {
        super(HttpStatus.TOO_MANY_REQUESTS, code, message);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    @Override
    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    /** "30초", "10분" 처럼 사람이 읽는 대기 시간 */
    protected static String waitText(long seconds) {
        return seconds < 60 ? seconds + "초" : (seconds + 59) / 60 + "분";
    }
}
