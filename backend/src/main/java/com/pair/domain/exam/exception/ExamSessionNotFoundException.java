package com.pair.domain.exam.exception;

import com.pair.global.error.NotFoundException;

/** 없는 시험 회차 */
public class ExamSessionNotFoundException extends NotFoundException {

    public ExamSessionNotFoundException(String message) {
        super("EXAM_SESSION_NOT_FOUND", message);
    }

    public ExamSessionNotFoundException(Long sessionId) {
        this("없는 회차입니다: " + sessionId);
    }
}
