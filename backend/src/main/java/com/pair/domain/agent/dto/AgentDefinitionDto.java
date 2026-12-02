package com.pair.domain.agent.dto;

import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;

/** maxOutputTokens 는 모델 호출 한 번의 출력 한도 */
public record AgentDefinitionDto(String name, String model, String effort, int maxOutputTokens, List<String> tools,
        AgentBudgetDto budget, JsonNode verdictSchema, String systemPrompt) {}
