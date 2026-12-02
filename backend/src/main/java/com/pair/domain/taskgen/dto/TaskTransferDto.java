package com.pair.domain.taskgen.dto;

import java.util.Map;

/**
 * 과제 묶음(기준 과제와 언어판) 하나를 옮긴 결과.
 * rows 는 표 이름별 행 수, files 는 S3 로 옮긴 PDF 수. DRY_RUN 이면 옮길 수(실제로는 아무것도 쓰지 않음).
 */
public record TaskTransferDto(String code, Status status, String message, Map<String, Integer> rows, int files) {

    public enum Status { MOVED, DRY_RUN, SKIPPED, FAILED }
}
