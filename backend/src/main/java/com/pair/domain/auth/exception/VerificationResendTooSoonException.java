package com.pair.domain.auth.exception;

import com.pair.global.error.BadRequestException;

/** 인증 코드를 다시 요청할 수 있는 간격이 지나지 않음 */
public class VerificationResendTooSoonException extends BadRequestException {

    public VerificationResendTooSoonException(long minutes) {
        super("VERIFICATION_RESEND_TOO_SOON", "인증 코드는 %d분 후 다시 요청할 수 있습니다.".formatted(minutes));
    }
}
