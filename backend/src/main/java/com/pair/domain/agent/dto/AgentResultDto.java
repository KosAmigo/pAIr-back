package com.pair.domain.agent.dto;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 에이전트 실행 결과. decided 면 verdict 가 판정 도구로 낸 JSON 이고, 아니면 verdict 는 null 이고 reason 에 못 한 이유가 있다
 * (예산 초과, 판정 없이 끝남, 모델 호출 실패). 쓰는 쪽은 decided 가 아니면 기존 방식 결과를 쓴다.
 */
public record AgentResultDto(Long runId, boolean decided, JsonNode verdict, String reason, int steps, int toolCalls,
        long inputTokens, long outputTokens, long cachedInputTokens, long millis) {}
