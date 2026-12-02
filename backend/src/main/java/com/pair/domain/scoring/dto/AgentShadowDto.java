package com.pair.domain.scoring.dto;

import java.util.List;

/**
 * 점수에는 쓰지 않고 기존 판정과 비교하려고 남기는 그림자 결과(리포트의 agentShadow).
 * decided 가 아니면 checks 는 비고 reason 에 못 한 이유가 있다(예산 초과, 모델 호출 실패, 오류).
 * costUsd 는 pair.pricing 가격으로 센 값(캐시 할인 없음). millis 는 에이전트 실행 시간.
 */
public record AgentShadowDto(String agent, String model, String effort, Long runId, boolean decided, String reason,
        int steps, int toolCalls, long inputTokens, long outputTokens, long cachedInputTokens, long cacheWriteInputTokens, double costUsd, long millis,
        List<CheckView> checks, List<String> notes) {

    /**
     * 항목 하나. status 는 리포트의 CheckOutcome.status 와 같은 말(DEDUCTED, PASSED, NO_EVIDENCE). evidence 는 코드가 확인한 것만,
     * droppedEvidence 는 찾을 수 없어 뺀 것. judgeStatus·judgeDeducted 는 같은 채점의 기존 판정 결과, agree 는 감점 여부가 같은지.
     */
    public record CheckView(String code, String status, boolean violated, int deducted, List<String> evidence, List<String> droppedEvidence,
            String reason, String judgeStatus, int judgeDeducted, boolean agree) {}
}
