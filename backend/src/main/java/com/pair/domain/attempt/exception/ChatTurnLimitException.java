package com.pair.domain.attempt.exception;

import com.pair.global.error.BadRequestException;

/** 응시당 AI 질문 횟수 한도에 도달함 */
public class ChatTurnLimitException extends BadRequestException {

    public ChatTurnLimitException(int maxTurns) {
        super("CHAT_TURN_LIMIT", "응시당 AI 질문 한도(" + maxTurns + "회)에 도달했습니다.");
    }
}
