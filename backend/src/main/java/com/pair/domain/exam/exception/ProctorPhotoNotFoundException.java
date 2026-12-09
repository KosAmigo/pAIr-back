package com.pair.domain.exam.exception;

import com.pair.global.error.NotFoundException;

/** 없는 사진 (점검 사진, 증거 사진, 이벤트 사진, 저장소의 사진 파일) */
public class ProctorPhotoNotFoundException extends NotFoundException {

    public ProctorPhotoNotFoundException(String message) {
        super("PROCTOR_PHOTO_NOT_FOUND", message);
    }
}
