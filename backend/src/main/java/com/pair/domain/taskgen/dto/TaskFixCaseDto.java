package com.pair.domain.taskgen.dto;

import java.util.List;

/** 평가 세트의 과제 하나와 그 과제의 지적들. track 은 DEV 나 BIZ */
public record TaskFixCaseDto(String id, String source, String track, String taskCode, List<TaskFixFindingDto> findings) {

    public TaskFixCaseDto {
        findings = findings == null ? List.of() : List.copyOf(findings);
    }
}
