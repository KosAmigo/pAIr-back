package com.pair.domain.taskstar.dto;

/** 별점 주기 (POST /api/attempts/{id}/stars): stars 는 1~5 */
public record TaskStarRequest(@jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(5) int stars) {}
