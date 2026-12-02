package com.pair.domain.agent.dto;

import com.fasterxml.jackson.databind.JsonNode;

/** decided 가 아니면 verdict 는 null 이고 reason 에 이유(예산 초과, 판정 없이 끝남, 모델 호출 실패)가 있다 */
public record AgentResultDto(Long runId, boolean decided, JsonNode verdict, String reason, int steps, int toolCalls,
        long inputTokens, long outputTokens, long cachedInputTokens, long cacheWriteInputTokens, long millis) {}
