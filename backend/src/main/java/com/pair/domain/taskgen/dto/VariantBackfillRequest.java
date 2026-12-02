package com.pair.domain.taskgen.dto;

import java.util.List;

/** 이미 저장된 Java 개발 과제에 Python·C++ 언어판을 붙일 과제 code 목록 */
public record VariantBackfillRequest(List<String> codes) {}
