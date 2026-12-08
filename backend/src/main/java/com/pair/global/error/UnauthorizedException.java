package com.pair.global.error;

import org.springframework.http.HttpStatus;

/** 401: 로그인하지 않았거나 로그인 정보가 틀림 */
public class UnauthorizedException extends BusinessException {

    public UnauthorizedException(String message) {
        this("UNAUTHORIZED", message);
    }

    public UnauthorizedException(String code, String message) {
        super(HttpStatus.UNAUTHORIZED, code, message);
    }
}
