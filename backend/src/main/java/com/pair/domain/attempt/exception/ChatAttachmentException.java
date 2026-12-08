package com.pair.domain.attempt.exception;

import com.pair.global.error.BadRequestException;

/** AI 질문 첨부가 규칙에 맞지 않음(개수, 형식, 출처, 중복, 길이) */
public class ChatAttachmentException extends BadRequestException {

    public ChatAttachmentException(String message) {
        super("CHAT_ATTACHMENT_INVALID", message);
    }
}
