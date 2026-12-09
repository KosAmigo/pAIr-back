package com.pair.global.config;

import java.util.Locale;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 과제 검수 스위치(pair.taskgen.review). consistency: 일관성 검수(C1~C3) 방식을 직군별로(dev, biz) 따로 정한다(에이전트 도입은 개발과 비개발을 따로 판단한다).
 * classic(기본, 자료 전체를 넣고 한 번 묻는다), shadow(classic 결과를 쓰고 에이전트도 돌려 기록만), agent(에이전트 결과를 쓴다)
 */
@ConfigurationProperties(prefix = "pair.taskgen.review")
public record TaskReviewProperties(Consistency consistency) {

    public static final String CLASSIC = "classic";
    public static final String SHADOW = "shadow";
    public static final String AGENT = "agent";

    public record Consistency(String dev, String biz) {}

    /** 이 직군의 일관성 검수 방식. 비었거나 모르는 값은 classic */
    public String consistencyMode(boolean dev) {
        String m = consistency == null ? null : dev ? consistency.dev() : consistency.biz();
        m = m == null ? "" : m.strip().toLowerCase(Locale.ROOT);
        return Set.of(SHADOW, AGENT).contains(m) ? m : CLASSIC;
    }
}
