package com.pair.domain.taskgen.exception;

import com.pair.global.error.NotFoundException;

/** 없는 과제 생성 작업(jobId) */
public class TaskGenJobNotFoundException extends NotFoundException {

    public TaskGenJobNotFoundException(Object jobId) {
        super("TASKGEN_JOB_NOT_FOUND", "없는 작업입니다: " + jobId);
    }
}
