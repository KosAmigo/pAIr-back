package com.pair.domain.auth.exception;

import com.pair.global.error.BadRequestException;

/** 이용약관과 개인정보 처리방침에 동의하지 않음 */
public class ConsentRequiredException extends BadRequestException {

    public ConsentRequiredException() {
        super("CONSENT_REQUIRED", "이용약관과 개인정보 처리방침에 동의해 주세요.");
    }
}
