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

    /** 에이전트 모델을 정하지 않았을 때의 기본값. 비어 있다고 classic review 모델(OpenAI)로 넘어가 비용이 새지 않게 한다 */
    public static final String DEFAULT_AGENT_MODEL = "claude-sonnet-5-5";

    /** 이 직군 일관성 에이전트의 모델: 지정한 값이 있으면 그것, 비었으면 Sonnet */
    public String agentModel(boolean dev) {
        String m = agentModel == null ? null : dev ? agentModel.dev() : agentModel.biz();
        return m == null || m.isBlank() ? DEFAULT_AGENT_MODEL : m.strip();
    }

    public static final String CLASSIC = "classic";
    public static final String SHADOW = "shadow";
    public static final String AGENT = "agent";
    /** 에이전트가 확정한 모순을 품질 게이트로 쓴다(개발만. 비개발에 설정해도 classic) */
    public static final String GATE = "gate";

    /** 비개발 전용 방식 pairs: 도구 없이 후보 쌍을 모델이 한 번에 판정한다. pairs 는 결과를 경고로(agent 처럼), pairs-gate 는 확정 모순을 품질 게이트로 쓴다 */
    public static final String PAIRS = "pairs";
    public static final String PAIRS_GATE = "pairs-gate";

    public record Consistency(String dev, String biz) {}

    private String raw(boolean dev) {
        String m = consistency == null ? null : dev ? consistency.dev() : consistency.biz();
        return m == null ? "" : m.strip().toLowerCase(Locale.ROOT);
    }

    /** 이 직군의 일관성 검수 방식(쓰는 방법). 비었거나 모르는 값은 classic. gate 는 개발에서만, pairs 와 pairs-gate 는 비개발에서만(각각 agent, gate 와 같게 쓴다) */
    public String consistencyMode(boolean dev) {
        String m = raw(dev);
        if (!dev && PAIRS.equals(m)) return AGENT;
        if (!dev && PAIRS_GATE.equals(m)) return GATE;
        if (GATE.equals(m)) return dev ? GATE : CLASSIC;
        return Set.of(SHADOW, AGENT).contains(m) ? m : CLASSIC;
    }

    /** 이 직군의 일관성 검수가 후보 쌍 한 번 판정(pairs)인가. 아니면 도구 에이전트 */
    public boolean usesPairs(boolean dev) {
        String m = raw(dev);
        return !dev && (PAIRS.equals(m) || PAIRS_GATE.equals(m));
    }
}
