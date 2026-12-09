package com.pair.global.error;

import org.springframework.http.HttpStatus;

/** 404: 찾는 대상이 없음(다른 회사 데이터를 숨길 때도 쓴다). 도메인은 TaskNotFoundException 처럼 이것을 상속한다 */
public class NotFoundException extends BusinessException {

    public NotFoundException(String message) {
        this("NOT_FOUND", message);
    }

    public NotFoundException(String code, String message) {
        super(HttpStatus.NOT_FOUND, code, message);
    }
}
