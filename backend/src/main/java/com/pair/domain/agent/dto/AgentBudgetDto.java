package com.pair.domain.agent.dto;

/**
 * 하나라도 넘으면 "판정 못 함"으로 끝낸다. maxTokens 는 모델 호출마다 낸 입력+출력 토큰의 합,
 * maxCostUsd 는 단가표(pair.pricing)로 센 실제 비용 상한($, 0 이하면 비용은 따지지 않는다).
 * maxSeconds 는 실행 전체의 시간으로, 진행 중인 모델 호출도 남은 시간 안에서만 기다린다
 */
public record AgentBudgetDto(int maxSteps, int maxToolCalls, long maxTokens, int maxSeconds, double maxCostUsd) {

    public static final AgentBudgetDto DEFAULT = new AgentBudgetDto(12, 30, 200_000, 180);

    public AgentBudgetDto(int maxSteps, int maxToolCalls, long maxTokens, int maxSeconds) {
        this(maxSteps, maxToolCalls, maxTokens, maxSeconds, 0);
    }
}
