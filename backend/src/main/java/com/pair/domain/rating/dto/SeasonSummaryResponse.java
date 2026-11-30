package com.pair.domain.rating.dto;

import java.time.Instant;

/** 끝난 시즌 하나 (GET /api/rankings/seasons). participants 는 그 시즌에 반영된 응시가 있던 사람 수 */
public record SeasonSummaryResponse(int id, Instant startsAt, Instant endsAt, long participants) {}
