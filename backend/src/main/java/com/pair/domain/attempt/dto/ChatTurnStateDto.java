package com.pair.domain.attempt.dto;

import java.time.Instant;
import java.util.List;

/** AI 턴에는 다시 실행에 필요한 요청 원문(request)을 그대로 남긴다. */
public record ChatTurnStateDto(
        int turn,
        String role,            // user | ai
        Instant at,
        String text,
        String provider,
        String model,
        AssistantRequest request,
        Long inputTokens,
        Long outputTokens,
        Long latencyMs) {

    /** 어시스턴트에 보낸 요청 원문. reasoningEffort 가 null 이면 모델 기본값. */
    public record AssistantRequest(String model, long maxOutputTokens, String reasoningEffort, String systemPrompt, List<Message> messages) {}

    public record Message(String role, String content) {}
}
