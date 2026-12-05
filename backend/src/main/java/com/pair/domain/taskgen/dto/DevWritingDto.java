package com.pair.domain.taskgen.dto;

import java.util.List;
import java.util.function.UnaryOperator;

/**
 * 2단계(DEV) 작성 결과: 응시자에게 보이는 글. notes 는 NOTES.md 내용(없으면 빈 문자열, 테스트형 과제만 쓴다),
 * artifacts 는 출력 비교형 과제의 업무 자료 파일들(이슈, 로그, 데이터, 문서 …), ticket 은 출력 비교형 과제의 업무 티켓 초안,
 * taskFollowUp 은 이 과제에 맞춘 후속 질문
 */
public record DevWritingDto(List<String> description, List<String> requirements, String notes, String taskFollowUp, List<Artifact> artifacts, TicketDraft ticket) {

    /** 업무 자료 파일 하나: 경로(설계도 artifacts 의 path)와 내용 */
    public record Artifact(String path, String content) {}

    /**
     * 업무 티켓에서 모델이 쓰는 부분: 제목, 우선순위(낮음·보통·높음), 요청자("이름(팀)"), 수용 기준, 함께 볼 자료 경로.
     * 번호(key)·상태·담당·기한과 배경(description 을 그대로)은 코드가 채운다
     */
    public record TicketDraft(String title, String priority, String requester, List<String> acceptance, List<String> links) {}

    public DevWritingDto(List<String> description, List<String> requirements, String notes, String taskFollowUp, List<Artifact> artifacts) {
        this(description, requirements, notes, taskFollowUp, artifacts, null);
    }

    public DevWritingDto(List<String> description, List<String> requirements, String notes, String taskFollowUp) {
        this(description, requirements, notes, taskFollowUp, List.of(), null);
    }

    public DevWritingDto(List<String> description, List<String> requirements, String notes) {
        this(description, requirements, notes, "", List.of(), null);
    }

    /** 티켓 초안만 바꾼 사본 */
    public DevWritingDto withTicket(TicketDraft t) {
        return new DevWritingDto(description, requirements, notes, taskFollowUp, artifacts, t);
    }

    /** 설명, 요구사항, NOTES, 업무 자료 내용에 f 를 적용한 사본(티켓과 CSV 자료는 그대로: 칸 구분을 건드리지 않는다) */
    public DevWritingDto mapText(UnaryOperator<String> f) {
        return new DevWritingDto(description == null ? null : description.stream().map(f).toList(), requirements == null ? null : requirements.stream().map(f).toList(),
                f.apply(notes), taskFollowUp, artifacts == null ? null : artifacts.stream().map(a -> a == null ? null : new Artifact(a.path(), a.path() != null && a.path().endsWith(".csv") ? a.content() : f.apply(a.content()))).toList(), ticket);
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
