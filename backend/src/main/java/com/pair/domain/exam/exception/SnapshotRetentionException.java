package com.pair.domain.exam.exception;

import com.pair.global.error.BadRequestException;

/** 사진 보관 연장 규칙(횟수, 시기, 동시 연장)에 맞지 않는다. 상태는 400 그대로 둔다 */
public class SnapshotRetentionException extends BadRequestException {

    public SnapshotRetentionException(String message) {
        super("SNAPSHOT_RETENTION_NOT_ALLOWED", message);
    }
}
