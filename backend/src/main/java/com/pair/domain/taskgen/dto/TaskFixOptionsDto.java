package com.pair.domain.taskgen.dto;

import java.util.Set;

/**
 * 건식 실행 설정. maxRewrites: 모델 다시 쓰기 상한(횟수), maxCostUsd: 다시 쓰기 비용 상한, paidChecks: 켤 유료 검사 이름(기본 꺼짐).
 * 에이전트 방식에서만 쓰는 값: maxSteps 는 모델 호출 상한, agentMaxCostUsd 는 과제당 총 비용 상한(에이전트 호출과 다시 쓰기 합). 비우면 설정값(pair.task-fix.agent.*)
 */
public record TaskFixOptionsDto(Integer maxRewrites, Double maxCostUsd, Set<String> paidChecks, Integer maxSteps, Double agentMaxCostUsd) {

    public static final int DEFAULT_MAX_REWRITES = 3;
    public static final double DEFAULT_MAX_COST_USD = 0.50;

    public TaskFixOptionsDto {
        maxRewrites = maxRewrites == null || maxRewrites < 0 ? DEFAULT_MAX_REWRITES : maxRewrites;
        maxCostUsd = maxCostUsd == null || maxCostUsd < 0 ? DEFAULT_MAX_COST_USD : maxCostUsd;
        paidChecks = paidChecks == null ? Set.of() : Set.copyOf(paidChecks);
        maxSteps = maxSteps == null || maxSteps <= 0 ? null : maxSteps;
        agentMaxCostUsd = agentMaxCostUsd == null || agentMaxCostUsd <= 0 ? null : agentMaxCostUsd;
    }

    public TaskFixOptionsDto(Integer maxRewrites, Double maxCostUsd, Set<String> paidChecks) {
        this(maxRewrites, maxCostUsd, paidChecks, null, null);
    }

    public static TaskFixOptionsDto defaults() {
        return new TaskFixOptionsDto(null, null, null);
    }
}
