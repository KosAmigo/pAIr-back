package com.pair.domain.taskgen.dto;

import java.util.Map;

/**
 * 생성 중 에이전트 수정을 한 번 시도한 결과. draft 가 null 이면 못 고쳐서 다시 쓰기로 넘긴다.
 * costUsd: 넘긴 경우에도 쓴 비용(생성 비용 상한에 들어간다), record: report 에 남길 기록
 */
public record GenFixOutcomeDto<D>(D draft, double costUsd, Map<String, Object> record) {}
