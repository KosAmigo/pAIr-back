package com.pair.domain.grader.exception;

import com.pair.global.error.NotFoundException;

/** 없는 실험 채점(runId) */
public class GraderRunNotFoundException extends NotFoundException {
    public GraderRunNotFoundException(String runId) {
        super("GRADER_RUN_NOT_FOUND", "없는 실험 채점입니다: " + runId);
    }
}
