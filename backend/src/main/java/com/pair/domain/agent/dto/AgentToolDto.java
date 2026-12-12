package com.pair.domain.agent.dto;

import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * description 은 영어, inputSchema 는 strict JSON Schema. handler 가 AgentToolException 을 던지면 모델에게 오류 결과로 돌아간다.
 * parallelSafe 가 false 인 도구(공유 상태를 고치는 쓰기 도구)가 한 턴에 하나라도 있으면 그 턴의 도구는 호출 순서대로 하나씩 실행한다
 */
public record AgentToolDto(String name, String description, String inputSchema, Function<JsonNode, String> handler, boolean parallelSafe) {

    /** 읽기 전용 도구: 같은 턴의 다른 도구와 함께 실행해도 된다 */
    public AgentToolDto(String name, String description, String inputSchema, Function<JsonNode, String> handler) {
        this(name, description, inputSchema, handler, true);
    }

    /** 쓰기 도구: 같은 턴에 있으면 순서대로 실행한다 */
    public static AgentToolDto serial(String name, String description, String inputSchema, Function<JsonNode, String> handler) {
        return new AgentToolDto(name, description, inputSchema, handler, false);
    }
}
