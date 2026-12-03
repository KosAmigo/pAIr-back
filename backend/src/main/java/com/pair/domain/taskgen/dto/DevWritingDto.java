package com.pair.domain.taskgen.dto;

import java.util.List;

/**
 * 2단계(DEV) 작성 결과: 응시자에게 보이는 글. notes 는 NOTES.md 내용(없으면 빈 문자열, 테스트형 과제만 쓴다),
 * artifacts 는 출력 비교형 과제의 업무 자료 파일들(이슈, 로그, 데이터, 문서 …), taskFollowUp 은 이 과제에 맞춘 후속 질문
 */
public record DevWritingDto(List<String> description, List<String> requirements, String notes, String taskFollowUp, List<Artifact> artifacts) {

    /** 업무 자료 파일 하나: 경로(설계도 artifacts 의 path)와 내용 */
    public record Artifact(String path, String content) {}

    public DevWritingDto(List<String> description, List<String> requirements, String notes, String taskFollowUp) {
        this(description, requirements, notes, taskFollowUp, List.of());
    }

    public DevWritingDto(List<String> description, List<String> requirements, String notes) {
        this(description, requirements, notes, "", List.of());
    }

    /** null 원소를 뺀 업무 자료 목록 */
    public List<Artifact> artifactList() {
        return artifacts == null ? List.of() : artifacts.stream().filter(a -> a != null && a.path() != null).toList();
    }

    /** 업무 자료 내용을 이어 붙인 글(글 검사와 답 쪽 입력용) */
    public String artifactText() {
        StringBuilder sb = new StringBuilder();
        for (Artifact a : artifactList()) {
            if (a.content() != null) sb.append(a.content()).append('\n');
        }
        return sb.toString();
    }
}
