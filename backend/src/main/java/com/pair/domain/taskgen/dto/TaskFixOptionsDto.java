package com.pair.domain.taskgen.dto;

import java.util.Set;

/**
 * 건식 실행 설정. maxRewrites: 모델 다시 쓰기 상한(횟수), maxCostUsd: 다시 쓰기 비용 상한, paidChecks: 켤 유료 검사 이름(기본 꺼짐).
 * 에이전트 방식에서만 쓰는 값: maxSteps 는 모델 호출 상한, agentMaxCostUsd 는 과제당 총 비용 상한(에이전트 호출과 다시 쓰기 합). 비우면 설정값(pair.task-fix.agent.*).
 * focus 가 비어 있지 않으면 그 검사만 막는 실패로 본다(에이전트 도구의 run_checks, 제출 검문, 코드 확정)
 */
public record TaskFixOptionsDto(Integer maxRewrites, Double maxCostUsd, Set<String> paidChecks, Integer maxSteps, Double agentMaxCostUsd, Set<String> focus) {

    public static final int DEFAULT_MAX_REWRITES = 3;
    public static final double DEFAULT_MAX_COST_USD = 0.50;

    public TaskFixOptionsDto {
        maxRewrites = maxRewrites == null || maxRewrites < 0 ? DEFAULT_MAX_REWRITES : maxRewrites;
        maxCostUsd = maxCostUsd == null || maxCostUsd < 0 ? DEFAULT_MAX_COST_USD : maxCostUsd;
        paidChecks = paidChecks == null ? Set.of() : Set.copyOf(paidChecks);
        maxSteps = maxSteps == null || maxSteps <= 0 ? null : maxSteps;
        agentMaxCostUsd = agentMaxCostUsd == null || agentMaxCostUsd <= 0 ? null : agentMaxCostUsd;
        focus = focus == null ? Set.of() : Set.copyOf(focus);
    }

    public TaskFixOptionsDto(Integer maxRewrites, Double maxCostUsd, Set<String> paidChecks, Integer maxSteps, Double agentMaxCostUsd) {
        this(maxRewrites, maxCostUsd, paidChecks, maxSteps, agentMaxCostUsd, null);
    }

    public TaskFixOptionsDto(Integer maxRewrites, Double maxCostUsd, Set<String> paidChecks) {
        this(maxRewrites, maxCostUsd, paidChecks, null, null, null);
    }

    /** 마무리 수정용: 이 이름의 검사(와 관련 적은 문서판)만 막는 검사로 본다. 나머지는 경고로만 보여 준다 */
    public TaskFixOptionsDto withFocus(Set<String> names) {
        return new TaskFixOptionsDto(maxRewrites, maxCostUsd, paidChecks, maxSteps, agentMaxCostUsd, names);
    }

    public static TaskFixOptionsDto defaults() {
        return new TaskFixOptionsDto(null, null, null);
    }
}
