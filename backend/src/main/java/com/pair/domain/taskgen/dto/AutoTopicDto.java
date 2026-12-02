package com.pair.domain.taskgen.dto;

import java.util.List;

/**
 * 자동 생성의 주제 하나(미리보기 응답·auto 요청의 topics). trapType 은 "R4 적용 순서"처럼 유형 번호와 이름.
 * minutes 는 이 주제의 제한 시간(골고루일 때 주제마다 다름). 비어 있으면 요청의 minutes 를 쓴다
 */
public record AutoTopicDto(String situation, String trap, String trapType, List<String> competencies, Integer minutes) {

    public AutoTopicDto(String situation, String trap, String trapType, List<String> competencies) {
        this(situation, trap, trapType, competencies, null);
    }

    public AutoTopicDto withMinutes(int m) {
        return new AutoTopicDto(situation, trap, trapType, competencies, m);
    }
}
