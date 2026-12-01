package com.pair.global.config;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 에이전트 설정(pair.agent). 에이전트 정의의 모델·강도는 resources/agent/*.md 에 기본값이 있고, 여기서 덮어쓴다(모델 교체는 설정 변경으로).
 * <p>
 * gradeShadow: 채점 에이전트 그림자 실행. 켜면 실제 채점 때 에이전트도 돌려 리포트 agentShadow 에 남기고, 점수에는 쓰지 않는다.
 */
@ConfigurationProperties(prefix = "pair.agent")
public record AgentProperties(GradeShadow gradeShadow, Flag soloSolver) {

    /** 과제 생성 에이전트 켜기(solo-solver: AI 단독 풀이). 기본 꺼짐, 꺼지면 기존 한 번 호출 */
    public record Flag(boolean enabled) {}

    public boolean soloSolverEnabled() {
        return soloSolver != null && soloSolver.enabled();
    }

    /** 기본 판정 항목: 대조·재계산이 필요한 항목 중 먼저 재 보는 네 개(AI_에이전트_설계.md 6장 2단계) */
    public static final List<String> DEFAULT_CHECKS = List.of("C1", "C2", "J3", "P3");

    /**
     * enabled: 실제 채점에서 그림자로 돌릴지(기본 꺼짐). 채점 툴 실험은 요청의 agent 옵션이 따로 켠다.
     * model, effort: 채점 에이전트 모델과 추론 강도(비면 정의 파일의 값). checks: 판정할 항목(비면 DEFAULT_CHECKS).
     */
    public record GradeShadow(boolean enabled, String model, String effort, List<String> checks) {
        public List<String> checksOrDefault() {
            return checks == null || checks.isEmpty() ? DEFAULT_CHECKS : checks;
        }
    }

    /** 채점 그림자 설정만 있는 값(테스트·기본) */
    public static AgentProperties ofShadow(GradeShadow shadow) {
        return new AgentProperties(shadow, null);
    }

    public static AgentProperties off() {
        return new AgentProperties(new GradeShadow(false, null, null, null), null);
    }

    public GradeShadow shadow() {
        return gradeShadow == null ? new GradeShadow(false, null, null, null) : gradeShadow;
    }
}
