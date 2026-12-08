package com.pair.domain.company.exception;

import com.pair.global.error.BadRequestException;

/** 기업 문의의 지금 상태에서는 할 수 없는 요청(이미 처리됨, 대기 중에는 숨길 수 없음 등) */
public class CompanyInquiryStateException extends BadRequestException {

    public CompanyInquiryStateException(String message) {
        super("INQUIRY_STATE_INVALID", message);
    }
}
