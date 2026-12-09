package com.pair.domain.company.exception;

import com.pair.global.error.BadRequestException;

/** 회원 명단(엑셀, CSV, 입력 목록)이 규칙에 맞지 않음 */
public class MemberRosterException extends BadRequestException {

    public MemberRosterException(String message) {
        super("MEMBER_ROSTER_INVALID", message);
    }
}
