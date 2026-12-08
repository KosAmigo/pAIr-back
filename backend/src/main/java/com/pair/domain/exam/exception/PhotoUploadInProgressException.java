package com.pair.domain.exam.exception;

import com.pair.global.error.BadRequestException;

/** 같은 사진을 다른 요청이 올리는 중이다. 잠시 뒤 다시 시도하면 된다 (상태는 지금처럼 400) */
public class PhotoUploadInProgressException extends BadRequestException {

    public PhotoUploadInProgressException(String message) {
        super("PHOTO_UPLOAD_IN_PROGRESS", message);
    }
}
