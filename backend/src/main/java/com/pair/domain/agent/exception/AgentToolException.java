package com.pair.domain.agent.exception;

/** 도구가 일을 못 하는 이유(없는 대상, 잘못된 입력). 메시지는 영어로, 모델에게 오류 결과로 그대로 돌아간다 */
public class AgentToolException extends RuntimeException {

    public AgentToolException(String message) {
        super(message);
    }
}
