package com.pair.domain.taskgen.dto;

import java.util.Map;

/**
 * 검토 노트의 지적 하나. file 은 고칠 대상(문서 경로나 제목, "description", "requirements", "question:문항번호"), 비우면 모든 문서.
 * args 는 SOURCES 의 question, files 처럼 코드가 쓰는 값. 정답 키 값 같은 정답 노출은 적지 않는다
 */
public record TaskFixFindingDto(FixKindDto kind, String file, String description, Map<String, String> args) {

    public TaskFixFindingDto {
        file = file == null ? "" : file;
        description = description == null ? "" : description;
        args = args == null ? Map.of() : Map.copyOf(args);
    }
}
