package com.pair.domain.task.exception;

import com.pair.global.error.BadRequestException;

/** 요청한 언어판이 그 과제 묶음에 없음 */
public class TaskLanguageNotFoundException extends BadRequestException {

    public TaskLanguageNotFoundException(String language) {
        super("TASK_LANGUAGE_NOT_FOUND", "이 과제에는 " + language + " 판이 없습니다.");
    }
}
