package com.pair.domain.report.dto;

/** 에이전트가 읽는 두 출처의 글. scores 는 채점 결과, task 는 과제 본문과 기준표 */
public record ReportQaMaterialDto(String scores, String task) {}
