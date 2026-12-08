package com.pair.domain.grader.exception;

import com.pair.global.error.BadRequestException;

/** 진행 중이 아닌 실험 채점을 멈추거나 조회하려 할 때 */
public class GraderRunNotActiveException extends BadRequestException {
    public GraderRunNotActiveException(String runId) {
        super("GRADER_RUN_NOT_ACTIVE", "진행 중인 실험 채점이 아닙니다: " + runId);
    }
}
