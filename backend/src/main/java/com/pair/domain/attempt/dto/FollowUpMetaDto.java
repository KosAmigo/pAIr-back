package com.pair.domain.attempt.dto;

/**
 * 후속 질문 하나의 부가 정보(질문 목록과 같은 순서).
 *
 * @param kind DECISION(결정) | CHECK(확인) | LIMIT(한계)
 * @param turn 질문이 가리킨 대화 턴 번호. 없으면 null
 * @param quote 그 턴의 짧은 인용. 없으면 null
 * @param generated 이 응시의 대화에서 뽑은 질문이면 true, 과제 고정 질문이면 false
 */
public record FollowUpMetaDto(String kind, Integer turn, String quote, boolean generated) {

    public static final String DECISION = "DECISION";
    public static final String CHECK = "CHECK";
    public static final String LIMIT = "LIMIT";

    public static FollowUpMetaDto fixed(String kind) {
        return new FollowUpMetaDto(kind, null, null, false);
    }
}
