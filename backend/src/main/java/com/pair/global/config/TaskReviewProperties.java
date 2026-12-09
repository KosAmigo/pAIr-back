package com.pair.global.config;

import java.util.Locale;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 과제 검수 스위치(pair.taskgen.review). consistency: 일관성 검수(C1~C3) 방식.
 * classic(기본, 자료 전체를 넣고 한 번 묻는다), shadow(classic 결과를 쓰고 에이전트도 돌려 기록만), agent(에이전트 결과를 쓴다)
 */
@ConfigurationProperties(prefix = "pair.taskgen.review")
public record TaskReviewProperties(String consistency) {

    public static final String CLASSIC = "classic";
    public static final String SHADOW = "shadow";
    public static final String AGENT = "agent";

    /** 모르는 값이나 빈 값은 classic */
    public String consistencyMode() {
        String m = consistency == null ? "" : consistency.strip().toLowerCase(Locale.ROOT);
        return Set.of(SHADOW, AGENT).contains(m) ? m : CLASSIC;
    }
}
