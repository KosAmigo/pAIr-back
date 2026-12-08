package com.pair.domain.grader.exception;

import com.pair.global.error.NotFoundException;

/** 없는 실험 채점 결과 파일 */
public class GraderResultNotFoundException extends NotFoundException {
    public GraderResultNotFoundException(String file) {
        super("GRADER_RESULT_NOT_FOUND", "없는 결과입니다: " + file);
    }
}
