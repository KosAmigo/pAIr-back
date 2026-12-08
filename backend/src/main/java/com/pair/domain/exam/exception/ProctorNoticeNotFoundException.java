package com.pair.domain.exam.exception;

import com.pair.global.error.NotFoundException;

/** 없는 감독 안내 */
public class ProctorNoticeNotFoundException extends NotFoundException {

    public ProctorNoticeNotFoundException() {
        super("PROCTOR_NOTICE_NOT_FOUND", "없는 안내입니다.");
    }
}
