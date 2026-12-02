package com.pair.domain.agent.dto;

import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;

/** description 은 영어, inputSchema 는 strict JSON Schema. handler 가 AgentToolException 을 던지면 모델에게 오류 결과로 돌아간다 */
public record AgentToolDto(String name, String description, String inputSchema, Function<JsonNode, String> handler) {}
