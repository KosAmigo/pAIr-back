package com.pair.domain.exam.exception;

import com.pair.global.error.NotFoundException;

/** 없는 감독 이벤트 (다른 회차의 이벤트도 같다) */
public class ProctorEventNotFoundException extends NotFoundException {

    public ProctorEventNotFoundException() {
        super("PROCTOR_EVENT_NOT_FOUND", "없는 이벤트입니다.");
    }
}
