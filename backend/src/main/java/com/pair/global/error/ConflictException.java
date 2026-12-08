package com.pair.global.error;

import org.springframework.http.HttpStatus;

/** 409: 지금 상태와 맞지 않는 요청(이미 등록된 이메일, 이미 시작한 시험 등) */
public class ConflictException extends BusinessException {

    public ConflictException(String message) {
        this("CONFLICT", message);
    }

    public ConflictException(String code, String message) {
        super(HttpStatus.CONFLICT, code, message);
    }
}
