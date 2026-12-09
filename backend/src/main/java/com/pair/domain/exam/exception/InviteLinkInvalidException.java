package com.pair.domain.exam.exception;

import com.pair.global.error.NotFoundException;

/** 형식이 틀렸거나 없는 입장 링크 (어느 쪽인지 알려 주지 않는다) */
public class InviteLinkInvalidException extends NotFoundException {

    public InviteLinkInvalidException() {
        super("INVITE_LINK_INVALID", "입장 링크가 올바르지 않습니다.");
    }
}
