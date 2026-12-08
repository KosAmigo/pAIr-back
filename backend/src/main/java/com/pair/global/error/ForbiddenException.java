package com.pair.global.error;

import org.springframework.http.HttpStatus;

/** 403: 로그인했지만 권한(역할)이 없음. 다른 회사 데이터는 존재를 숨기려고 404 로 돌려준다 */
public class ForbiddenException extends BusinessException {

    public ForbiddenException(String message) {
        this("FORBIDDEN", message);
    }

    public ForbiddenException(String code, String message) {
        super(HttpStatus.FORBIDDEN, code, message);
    }
}
