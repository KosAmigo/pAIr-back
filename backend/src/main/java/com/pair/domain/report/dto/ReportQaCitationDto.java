package com.pair.domain.report.dto;

/** source: scores(채점 결과) 또는 task(과제). quote 는 그 출처 글에서 글자 그대로 확인된 문구 */
public record ReportQaCitationDto(String source, String quote) {}
