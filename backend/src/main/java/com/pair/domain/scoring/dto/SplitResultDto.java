package com.pair.domain.scoring.dto;

import java.util.List;

/**
 * 조사 에이전트의 결과. decided 가 아니면 shown 은 null 이고 undecided 에 이유(예산 초과, 근거 인용이 기록에 없음, 모델 호출 실패)가 있다.
 * evidence 는 기록에 글자 그대로 있다고 확인된 인용만(출처는 #T03, 후속 Q1, 파일 경로 꼴), dropped 는 확인에 실패해 버린 인용 수
 */
public record SplitResultDto(boolean decided, Boolean shown, String reason, List<String> evidence, int dropped, String undecided,
        long inputTokens, long outputTokens, int steps, int toolCalls, long millis, Long runId, String model, String effort) {

    public static SplitResultDto failed(String undecided, String model, String effort) {
        return new SplitResultDto(false, null, null, List.of(), 0, undecided, 0, 0, 0, 0, 0, null, model, effort);
    }
}
