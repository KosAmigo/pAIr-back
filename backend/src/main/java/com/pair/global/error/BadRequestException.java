package com.pair.global.error;

import org.springframework.http.HttpStatus;

/** 400: 입력이 잘못됨. 단순한 입력 오류는 이것을 바로 쓰고, 이름이 필요한 오류는 이것을 상속한다 */
public class BadRequestException extends BusinessException {

    public BadRequestException(String message) {
        this("BAD_REQUEST", message);
    }

    public BadRequestException(String code, String message) {
        super(HttpStatus.BAD_REQUEST, code, message);
    }
}
