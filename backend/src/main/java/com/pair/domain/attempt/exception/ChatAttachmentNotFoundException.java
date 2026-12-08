package com.pair.domain.attempt.exception;

import com.pair.global.error.NotFoundException;

/** AI 질문에 붙이려는 자료(파일, 결과, 첨부)가 없음 */
public class ChatAttachmentNotFoundException extends NotFoundException {

    public ChatAttachmentNotFoundException(String message) {
        super("ATTACHMENT_NOT_FOUND", message);
    }
}
