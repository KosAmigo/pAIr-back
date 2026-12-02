package com.pair.domain.taskgen.dto;

import java.util.List;

/** 출력 비교형 사례 단계의 모델 출력: 계획한 사례마다 입력(.in) 내용. 기대 출력은 쓰지 않는다 */
public record CaseInputDto(List<Item> cases) {

    /** name 은 설계도 계획의 사례 이름 그대로, input 은 한 줄에 명령 하나 */
    public record Item(String name, String input) {}
}
