package com.pair.domain.agent.exception;

/** 메시지는 영어로 쓴다. 모델에게 오류 결과로 그대로 돌아간다 */
public class AgentToolException extends RuntimeException {

    public AgentToolException(String message) {
        super(message);
    }
}
