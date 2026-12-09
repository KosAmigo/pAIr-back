package com.pair.domain.task.exception;

import com.pair.global.error.NotFoundException;

/** 과제 code 에 해당하는 과제가 없을 때. 다른 도메인도 과제 없음은 이 예외를 쓴다 */
public class TaskNotFoundException extends NotFoundException {
    public TaskNotFoundException(String taskCode) {
        super("TASK_NOT_FOUND", "없는 과제입니다: " + taskCode);
    }
}
