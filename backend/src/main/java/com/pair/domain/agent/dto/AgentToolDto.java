package com.pair.domain.agent.dto;

import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 에이전트가 부를 수 있는 도구 하나. description 은 영어, inputSchema 는 JSON Schema(strict: additionalProperties false).
 * handler 는 입력(JSON)을 받아 짧은 글을 돌려주고, 잘못된 입력·없는 대상은 AgentToolException 으로 알린다(모델에게 오류 결과로 돌아간다).
 */
public record AgentToolDto(String name, String description, String inputSchema, Function<JsonNode, String> handler) {}
