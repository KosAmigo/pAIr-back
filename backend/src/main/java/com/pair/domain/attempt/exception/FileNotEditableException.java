package com.pair.domain.attempt.exception;

import com.pair.global.error.BadRequestException;

/** 읽기 전용이거나 새로 만들 수 없는 위치의 파일을 고치려 함 */
public class FileNotEditableException extends BadRequestException {

    public FileNotEditableException(String message) {
        super("FILE_NOT_EDITABLE", message);
    }
}
