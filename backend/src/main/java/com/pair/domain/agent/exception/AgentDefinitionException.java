package com.pair.domain.agent.exception;

/** 에이전트 정의 파일이 없거나 형식이 틀림(없는 도구 이름 포함). 설정 실수라 실행 전에 알린다 */
public class AgentDefinitionException extends RuntimeException {

    public AgentDefinitionException(String message) {
        super(message);
    }
}
