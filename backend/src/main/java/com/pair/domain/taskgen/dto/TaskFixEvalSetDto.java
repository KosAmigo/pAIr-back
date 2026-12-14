package com.pair.domain.taskgen.dto;

import java.util.List;

/** 평가 세트 파일(src/test/resources/taskfix/eval-18.json)의 모양: 검토 노트의 지적을 과제별로 옮겨 적은 것. 정답 키 값 같은 정답 노출은 넣지 않는다 */
public record TaskFixEvalSetDto(String set, List<TaskFixCaseDto> cases) {

    public TaskFixEvalSetDto {
        cases = cases == null ? List.of() : List.copyOf(cases);
    }
}
