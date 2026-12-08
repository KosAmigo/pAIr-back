package com.pair.domain.grader.exception;

import com.pair.global.error.NotFoundException;

/** 없는 채점 프롬프트 버전(name) */
public class PromptVersionNotFoundException extends NotFoundException {

    public PromptVersionNotFoundException(String id) {
        super("PROMPT_VERSION_NOT_FOUND", "없는 프롬프트 버전입니다: " + id);
    }
}
