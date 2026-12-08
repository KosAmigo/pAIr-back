package com.pair.domain.taskstar.exception;

import com.pair.global.error.BadRequestException;

/** 별점을 줄 수 없는 응시(채점까지 끝낸 내 자가진단 응시만 가능) */
public class TaskNotRatableException extends BadRequestException {

    public TaskNotRatableException() {
        super("TASK_NOT_RATABLE", "채점까지 끝낸 내 자가진단 응시에서만 별점을 줄 수 있습니다.");
    }
}
