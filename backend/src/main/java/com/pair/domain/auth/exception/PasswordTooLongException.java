package com.pair.domain.auth.exception;

import com.pair.global.error.BadRequestException;

/** 비밀번호가 BCrypt 가 받는 72바이트(UTF-8)를 넘음. 기업 계정 비밀번호 변경에서도 같이 쓴다 */
public class PasswordTooLongException extends BadRequestException {

    public PasswordTooLongException() {
        super("PASSWORD_TOO_LONG", "비밀번호는 UTF-8 기준 72바이트 이하여야 합니다.");
    }
}
