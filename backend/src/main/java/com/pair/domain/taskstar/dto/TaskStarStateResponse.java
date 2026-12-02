package com.pair.domain.taskstar.dto;

/**
 * 응시 하나에서 본 별점 상태 (GET·POST /api/attempts/{id}/stars, 리포트 화면).
 * status: RATABLE(별점을 줄 수 있음) / PENDING(아직 채점 전) / NOT_ELIGIBLE(실전·기업·관리자 계정·복기 분기라 대상 아님).
 * myStars 는 이 과제에 내가 준 별점(없으면 null). 다른 응시로 준 별점도 보인다.
 */
public record TaskStarStateResponse(String status, Integer myStars) {}
