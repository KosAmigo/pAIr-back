package com.pair.global.error;

import org.springframework.http.HttpStatus;

/**
 * 상태와 code 를 직접 정하는 업무 오류. 응답 본문은 {"message","code"} (프론트가 문장이 아니라 code 로 분기할 때 쓴다).
 * 상태가 400/404/409 처럼 흔하면 BadRequestException 등을 상속한 이름 있는 예외를 먼저 고려한다.
 */
public class CodedException extends BusinessException {

    public CodedException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    public CodedException(HttpStatus status, String code, String message, Throwable cause) {
        super(status, code, message, cause);
    }
}
