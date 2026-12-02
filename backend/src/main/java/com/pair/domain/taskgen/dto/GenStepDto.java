package com.pair.domain.taskgen.dto;

import com.pair.domain.taskgen.entity.GenStep;
import java.util.List;

/** 생성 작업이 알리는 진행 한 번. key 가 null 이면 옛 한 번에 만들기(단계 없음). attempt 는 생성기가 채운다(1부터), redo 는 다시 도는 만들기 단계 */
public record GenStepDto(GenStep key, String text, int attempt, String detail, List<GenStep> redo) {

    public static GenStepDto of(GenStep key, String text) {
        return new GenStepDto(key, text, 1, null, List.of());
    }

    public static GenStepDto of(GenStep key, String text, String detail) {
        return new GenStepDto(key, text, 1, detail, List.of());
    }

    public GenStepDto with(int attempt, List<GenStep> redo) {
        return new GenStepDto(key, text, attempt, detail, redo);
    }
}
