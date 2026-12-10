package com.pair.domain.taskgen.dto;

import java.util.Set;

/** 건식 실행 설정. maxRewrites: 모델 다시 쓰기 상한(횟수), maxCostUsd: 다시 쓰기 비용 상한, paidChecks: 켤 유료 검사 이름(기본 꺼짐) */
public record TaskFixOptionsDto(Integer maxRewrites, Double maxCostUsd, Set<String> paidChecks) {

    public static final int DEFAULT_MAX_REWRITES = 3;
    public static final double DEFAULT_MAX_COST_USD = 0.50;

    public TaskFixOptionsDto {
        maxRewrites = maxRewrites == null || maxRewrites < 0 ? DEFAULT_MAX_REWRITES : maxRewrites;
        maxCostUsd = maxCostUsd == null || maxCostUsd < 0 ? DEFAULT_MAX_COST_USD : maxCostUsd;
        paidChecks = paidChecks == null ? Set.of() : Set.copyOf(paidChecks);
    }

    public static TaskFixOptionsDto defaults() {
        return new TaskFixOptionsDto(null, null, null);
    }
}
