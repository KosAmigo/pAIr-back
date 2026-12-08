package com.pair.domain.exam.exception;

import com.pair.global.error.NotFoundException;

/** 없는 대상자 (다른 회차의 대상자도 같다) */
public class ExamParticipantNotFoundException extends NotFoundException {

    public ExamParticipantNotFoundException() {
        super("EXAM_PARTICIPANT_NOT_FOUND", "없는 대상자입니다.");
    }
}
