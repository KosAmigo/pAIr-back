package com.pair.domain.attempt.dto;

import java.time.Instant;

import com.fasterxml.jackson.databind.JsonNode;

/** 관리자용 이전 리포트 한 건. report 는 그때의 리포트 전체 */
public record AttemptReportHistoryResponse(long id, String scheme, Integer total, String reason, Instant reportUpdatedAt,
        Instant archivedAt, JsonNode report) {
}
