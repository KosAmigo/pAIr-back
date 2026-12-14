package com.pair.domain.report.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 관리자가 응시 리포트에 던지는 질문 */
public record ReportQaRequest(@NotBlank @Size(max = 500) String question) {}
