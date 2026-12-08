package com.pair.domain.company.exception;

import com.pair.global.error.NotFoundException;

/** 없거나 삭제된 회사 */
public class CompanyNotFoundException extends NotFoundException {

    public CompanyNotFoundException() {
        super("COMPANY_NOT_FOUND", "회사를 찾을 수 없습니다.");
    }
}
