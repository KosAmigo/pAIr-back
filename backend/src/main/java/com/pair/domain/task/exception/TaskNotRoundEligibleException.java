package com.pair.domain.task.exception;

import com.pair.global.error.BadRequestException;

/** 회차에 넣을 수 없는 과제(기업 실전용이 아니거나 공개하지 않음)를 넣으려 할 때 */
public class TaskNotRoundEligibleException extends BadRequestException {
    public TaskNotRoundEligibleException(String message) {
        super("TASK_NOT_ROUND_ELIGIBLE", message);
    }
}
