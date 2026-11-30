package com.pair.domain.agent.dto;

import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 에이전트 정의(resources/agent/{name}.md): 모델, 추론 강도, 쓸 수 있는 도구, 예산, 판정 도구(submit_verdict)의 입력 스키마, 시스템 글.
 * maxOutputTokens 는 모델 호출 한 번의 출력 한도.
 */
public record AgentDefinitionDto(String name, String model, String effort, int maxOutputTokens, List<String> tools,
        AgentBudgetDto budget, JsonNode verdictSchema, String systemPrompt) {}
