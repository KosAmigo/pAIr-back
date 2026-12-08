package com.pair.domain.attempt.exception;

import com.pair.global.error.NotFoundException;

/** 없거나 내 것이 아닌 체크포인트 */
public class CheckpointNotFoundException extends NotFoundException {

    public CheckpointNotFoundException(String message) {
        super("CHECKPOINT_NOT_FOUND", message);
    }
}
