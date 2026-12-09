package com.pair.domain.company.exception;

import com.pair.global.error.NotFoundException;

/** 없는 기업 문의 */
public class CompanyInquiryNotFoundException extends NotFoundException {

    public CompanyInquiryNotFoundException() {
        super("INQUIRY_NOT_FOUND", "기업 문의를 찾을 수 없습니다.");
    }
}
