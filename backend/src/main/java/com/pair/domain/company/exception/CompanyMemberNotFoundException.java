package com.pair.domain.company.exception;

import com.pair.global.error.NotFoundException;

/** 없거나 같은 회사가 아닌 기업 회원(매니저, 감독관) */
public class CompanyMemberNotFoundException extends NotFoundException {

    public CompanyMemberNotFoundException(String message) {
        super("MEMBER_NOT_FOUND", message);
    }
}
