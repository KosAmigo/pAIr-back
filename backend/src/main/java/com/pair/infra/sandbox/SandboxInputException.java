package com.pair.infra.sandbox;

import com.pair.global.error.BadRequestException;

/** 응시자가 보낸 코드·파일 경로가 실행·분석 한도를 넘거나 작업 폴더 밖을 가리킴. 메시지는 사용자에게 그대로 보인다 */
public class SandboxInputException extends BadRequestException {

    public SandboxInputException(String message) {
        super("SANDBOX_INPUT_INVALID", message);
    }

    public SandboxInputException(String message, Throwable cause) {
        this(message);
        initCause(cause);
    }
}
