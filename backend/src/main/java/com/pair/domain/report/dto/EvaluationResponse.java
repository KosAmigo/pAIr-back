package com.pair.domain.report.dto;

import java.util.List;
import java.util.Map;

/**
 * 실전 리포트의 평가 칸(기업 담당자용). 응시자 이름과 다른 회사 정보는 넣지 않는다.
 * total, percentile, rank, of: 같은 회차에서 채점이 끝난 응시자 기준 위치. total 은 회차 총점(과제가 여러 개면 합산), rank 는 동점이 같은 순위(1, 2, 2, 4),
 * of 는 채점이 끝난 응시자 수, percentile 은 이보다 낮은 점수를 받은 응시자 비율(0~100, 클수록 위).
 */
public record EvaluationResponse(
        int total, double percentile, int rank, int of,
        Focus focus, Map<String, Integer> focusScores,
        List<String> strengths, List<String> risks,
        List<Item> items,
        Boolean hiddenFlawCaught,
        Proctor proctor,
        long timeUsedSec, long timeLimitSec, boolean autoSubmitted) {

    public record Focus(String key, String label, List<String> competencies) {}

    /** agreement: AGREE(채점 모델 판정이 일치) / SPLIT(판정이 엇갈린 체크가 있음) */
    public record Item(String competency, int score, int max, List<Evidence> evidence, String agreement) {}

    public record Evidence(int turn, String quote) {}

    public record Proctor(long total, Map<String, Long> byType) {}
}
