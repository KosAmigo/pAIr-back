package com.pair.domain.report.dto;

/**
 * 리포트 조회 응답의 reportAsk 칸. enabled 는 스위치가 켜져 있고 지금 사용자가 이 응시에 질문할 수 있을 때만 true.
 * creditCost 는 응시자 모드에서 질문 한 번에 차감할 크레딧이고, 무료(관리자, 담당자)이거나 질문할 수 없으면 null
 */
public record ReportAskDto(boolean enabled, Integer creditCost) {

    public static final ReportAskDto OFF = new ReportAskDto(false, null);
}
