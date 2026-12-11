package com.pair.domain.report.dto;

import java.util.List;

/**
 * status: ANSWERED(근거와 함께 답함), NO_EVIDENCE(리포트에 근거가 없음), FAILED(답을 만들지 못함: 예산 초과, 인용 검증 실패 등).
 * citations 는 코드가 원문에서 확인한 인용만 담는다. runId 는 agent_runs 기록
 */
public record ReportQaResponse(String status, String answer, List<ReportQaCitationDto> citations, String reason, Long runId, String model,
        long inputTokens, long outputTokens, int steps, int toolCalls, long millis) {

    public static final String ANSWERED = "ANSWERED";
    public static final String NO_EVIDENCE = "NO_EVIDENCE";
    public static final String FAILED = "FAILED";

    public static ReportQaResponse failed(String reason, String model) {
        return new ReportQaResponse(FAILED, "답을 만들지 못했습니다.", List.of(), reason, null, model, 0, 0, 0, 0, 0);
    }
}
