package com.pair.domain.taskgen.dto;

import java.util.List;
import java.util.Map;

/**
 * 저장된 과제의 고칠 수 있는 부분을 담은 사본(메모리 전용, DB 에 쓰지 않는다). 개발 과제는 docs 에 언어판마다 같은 경로의 글이 들어 있다.
 * questionSources: 문항 번호 → 근거 파일 경로, filePaths: 과제의 모든 파일 경로,
 * protectedTexts: 표 줄을 줄이거나 다시 쓸 때 지킬 사실 문장
 */
public record TaskFixTaskDto(String taskCode, String track, List<TaskFixDocDto> docs, Map<String, List<String>> questionSources,
        List<String> filePaths, List<String> protectedTexts) {

    public TaskFixTaskDto {
        docs = docs == null ? List.of() : List.copyOf(docs);
        questionSources = questionSources == null ? Map.of() : Map.copyOf(questionSources);
        filePaths = filePaths == null ? List.of() : List.copyOf(filePaths);
        protectedTexts = protectedTexts == null ? List.of() : List.copyOf(protectedTexts);
    }

    public TaskFixTaskDto withDocs(List<TaskFixDocDto> next) {
        return new TaskFixTaskDto(taskCode, track, next, questionSources, filePaths, protectedTexts);
    }

    public TaskFixTaskDto withSources(Map<String, List<String>> next) {
        return new TaskFixTaskDto(taskCode, track, docs, next, filePaths, protectedTexts);
    }
}
