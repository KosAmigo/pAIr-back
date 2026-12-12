package com.pair.domain.attempt.dto;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

/**
 * 응시 상태 조회 응답의 attempt 칸. 응시 상태 그대로에 followUpGenerating 만 더한다.
 * followUpGenerating 이 true 면 후속 질문을 아직 만드는 중이라 followUpQuestions 가 비어 있다(화면이 다시 읽는다).
 */
public record AttemptFollowUpDto(@JsonUnwrapped AttemptStateDto attempt, boolean followUpGenerating) {}
