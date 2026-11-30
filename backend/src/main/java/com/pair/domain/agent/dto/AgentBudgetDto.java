package com.pair.domain.agent.dto;

/** 에이전트 한 번 실행의 상한. 하나라도 넘으면 "판정 못 함"으로 끝낸다. maxTokens 는 모델 호출마다 낸 입력+출력 토큰의 합 */
public record AgentBudgetDto(int maxSteps, int maxToolCalls, long maxTokens, int maxSeconds) {

    public static final AgentBudgetDto DEFAULT = new AgentBudgetDto(12, 30, 200_000, 180);
}
