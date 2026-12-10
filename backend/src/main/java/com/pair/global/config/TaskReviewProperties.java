package com.pair.global.config;

import java.util.Locale;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * 과제 검수 스위치(pair.taskgen.review). consistency: 일관성 검수(C1~C3) 방식을 직군별로(dev, biz) 따로 정한다(에이전트 도입은 개발과 비개발을 따로 판단한다).
 * classic(기본, 자료 전체를 넣고 한 번 묻는다), shadow(classic 결과를 쓰고 에이전트도 돌려 기록만), agent(에이전트 결과를 쓴다).
 * agentModel: 일관성 에이전트가 쓸 모델도 직군별로(dev, biz). 비우면(기본) 그 직군의 품질 게이트 review 단계 모델을 따른다(평가에서 다른 모델을 시험할 때만 지정한다)
 */
@ConfigurationProperties(prefix = "pair.taskgen.review")
public record TaskReviewProperties(Consistency consistency, AgentModel agentModel) {

    /** 설정 바인딩은 이 생성자로 한다(생성자가 둘이라 지정이 필요하다) */
    @ConstructorBinding
    public TaskReviewProperties {
    }

    /** 에이전트 모델을 따로 정하지 않고 만든다 */
    public TaskReviewProperties(Consistency consistency) {
        this(consistency, null);
    }

    public record AgentModel(String dev, String biz) {}

    /** 이 직군 일관성 에이전트의 모델: 지정한 값이 있으면 그것, 없으면 fallback(그 직군 review 단계 모델) */
    public String agentModelOr(boolean dev, String fallback) {
        String m = agentModel == null ? null : dev ? agentModel.dev() : agentModel.biz();
        return m == null || m.isBlank() ? fallback : m.strip();
    }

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
