package com.pair.global.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 에이전트 설정(pair.agent). 에이전트 정의의 모델·강도는 resources/agent/*.md 에 기본값이 있고, 여기서 덮어쓴다(모델 교체는 설정 변경으로).
 */
@ConfigurationProperties(prefix = "pair.agent")
public record AgentProperties(Flag soloSolver) {

    /** 과제 생성 에이전트 켜기(solo-solver: AI 단독 풀이). 기본 꺼짐, 꺼지면 기존 한 번 호출 */
    public record Flag(boolean enabled) {}

    public boolean soloSolverEnabled() {
        return soloSolver != null && soloSolver.enabled();
    }

}
