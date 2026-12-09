package com.pair.domain.exam.exception;

import com.pair.global.error.BadRequestException;

/** 보관 기간이 지나 지워진 사진 */
public class ProctorPhotoDeletedException extends BadRequestException {

    public ProctorPhotoDeletedException() {
        super("PROCTOR_PHOTO_DELETED", "보관 기간이 지나 삭제된 사진입니다.");
    }
}
