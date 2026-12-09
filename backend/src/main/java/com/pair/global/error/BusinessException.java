package com.pair.global.error;

import org.springframework.http.HttpStatus;

/**
 * 사용자에게 그대로 보여 줘도 되는, 예상된 업무 오류의 뿌리.
 * 응답은 {"message", "code"} 이고 상태는 {@link #status()} 다. {@link ApiExceptionHandler} 가 한 곳에서 처리한다.
 * 일어나면 버그인 것(설정 누락, 직렬화 실패, 도달 불가 분기)은 이 계층이 아니라 JDK 예외로 던진다.
 * code 는 대문자 스네이크(예: TASK_NOT_FOUND). 프론트가 code 로 분기하는 것은 이름을 바꾸지 않는다.
 */
public abstract class BusinessException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    protected BusinessException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    protected BusinessException(HttpStatus status, String code, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    /** 다시 시도해도 되는 때까지 남은 초. 있으면 응답에 Retry-After 헤더가 붙는다 */
    public Long retryAfterSeconds() {
        return null;
    }
}
