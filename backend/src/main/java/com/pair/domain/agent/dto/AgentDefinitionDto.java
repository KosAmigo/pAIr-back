package com.pair.domain.agent.dto;

import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * maxOutputTokens 는 모델 호출 한 번의 출력 한도. toolsets 는 실행 때 코드가 넘기는 도구 묶음의 이름(정의 파일의 toolsets). 러너가 실행 때 넘긴 묶음이 여기 적힌 것 안에 드는지 확인한다.
 * tools 는 러너에 등록된 도구를 이름으로 고르는 목록이다
 */
public record AgentDefinitionDto(String name, String model, String effort, int maxOutputTokens, List<String> tools,
        AgentBudgetDto budget, JsonNode verdictSchema, String systemPrompt, List<String> toolsets) {

    public AgentDefinitionDto(String name, String model, String effort, int maxOutputTokens, List<String> tools,
            AgentBudgetDto budget, JsonNode verdictSchema, String systemPrompt) {
        this(name, model, effort, maxOutputTokens, tools, budget, verdictSchema, systemPrompt, List.of());
    }
}
