package com.pair.domain.taskgen.dto;

import java.util.List;
import java.util.Map;

/**
 * 평가 세트 실행 결과. ways: 지적을 CODE, REWRITE, NONE 으로 나눈 개수(과제 사본이 없어도 나온다),
 * cases: 사본이 있는 과제의 건식 실행 결과(없으면 result 가 null), verdicts: 판정별 과제 수
 */
public record TaskFixEvalResponse(String set, int findings, Map<String, Integer> ways, Map<String, Integer> verdicts, double costUsd,
        List<CaseResult> cases) {

    public record CaseResult(String id, String taskCode, String note, TaskFixResultDto result) {}
}
