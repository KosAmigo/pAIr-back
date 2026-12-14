package com.pair.domain.report.dto;

import java.util.List;

/**
 * 에이전트가 읽는 두 출처의 글. scores 는 채점 결과, task 는 과제 본문과 기준표.
 * applicant 는 응시자 모드(자가진단 본인)인지. 이때 task 에는 채점 기준의 숨은 힌트가 없고,
 * hidden 에 응시자에게 숨겨진 자료의 글(숨은 파일, 함정 설명, 채점 기준의 숨은 힌트)이 든다.
 * hidden 은 도구에는 절대 나가지 않고, 답이 이 글을 그대로 옮겼는지 검사하는 데만 쓴다. 전체 모드는 hidden 이 비어 있다
 */
public record ReportQaMaterialDto(String scores, String task, boolean applicant, List<String> hidden) {

    public ReportQaMaterialDto(String scores, String task) {
        this(scores, task, false, List.of());
    }
}
