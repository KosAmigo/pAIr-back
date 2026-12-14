package com.pair.domain.report.dto;

import java.util.List;

/**
 * status: ANSWERED(근거와 함께 답함), NO_EVIDENCE(리포트에 근거가 없음), FAILED(답을 만들지 못함: 예산 초과, 인용 검증 실패 등).
 * citations 는 코드가 원문에서 확인한 인용만 담는다. runId 는 agent_runs 기록.
 * creditsCharged 는 이번 질문에 실제로 차감된 크레딧(FAILED 로 돌려줬거나 면제면 0), balance 는 차감 대상일 때만 처리 뒤 잔액(아니면 null).
 * 응시자 모드 응답은 내부 값(runId, model, 토큰, 시간)을 비운다
 */
public record ReportQaResponse(String status, String answer, List<ReportQaCitationDto> citations, String reason, Long runId, String model,
        long inputTokens, long outputTokens, int steps, int toolCalls, long millis, int creditsCharged, Integer balance) {

    public static final String ANSWERED = "ANSWERED";
    public static final String NO_EVIDENCE = "NO_EVIDENCE";
    public static final String FAILED = "FAILED";
    public static final String HIDDEN_REFUSAL = "공개할 수 없는 내용이라 답하지 않았습니다";

    public ReportQaResponse(String status, String answer, List<ReportQaCitationDto> citations, String reason, Long runId, String model,
            long inputTokens, long outputTokens, int steps, int toolCalls, long millis) {
        this(status, answer, citations, reason, runId, model, inputTokens, outputTokens, steps, toolCalls, millis, 0, null);
    }

    public static ReportQaResponse failed(String reason, String model) {
        return new ReportQaResponse(FAILED, "답을 만들지 못했습니다.", List.of(), reason, null, model, 0, 0, 0, 0, 0);
    }

    public ReportQaResponse withCredit(int charged, Integer balanceAfter) {
        return new ReportQaResponse(status, answer, citations, reason, runId, model, inputTokens, outputTokens, steps, toolCalls, millis, charged, balanceAfter);
    }

    /** 응시자에게 내보낼 모양: status, answer, citations, 크레딧만 남기고 내부 값은 비운다 */
    public ReportQaResponse forApplicant() {
        return new ReportQaResponse(status, answer, citations, null, null, null, 0, 0, 0, 0, 0, creditsCharged, balance);
    }
}
