package com.pair.infra.ai;

import com.pair.global.config.PairProperties;

/**
 * 채점 모델 하나(이중 채점의 한 쪽). 호출은 모두 ModelClient 를 지나가므로 회사는 모델 이름(claude-*, gpt-*)으로 정해진다.
 * label 은 화면·기록에 쓰는 이름("claude", "openai")일 뿐 호출 방법과 상관없다. 프롬프트 앞부분(cachedPrefix)은 프롬프트 캐시로 재사용한다.
 */
public record ModelJudge(String label, PairProperties.Model cfg, ModelClient client, boolean claudeCache) implements Judge {

    /** Claude 프롬프트 캐시를 끈 채로 쓴다(기본) */
    public ModelJudge(String label, PairProperties.Model cfg, ModelClient client) {
        this(label, cfg, client, false);
    }

    @Override
    public String name() {
        return label;
    }

    @Override
    public String model() {
        return cfg.model();
    }

    @Override
    public int calls() {
        return cfg.callsOrOne();
    }

    @Override
    public <T> Result<T> judge(String system, String cachedPrefix, String user, Class<T> type) {
        ModelClient.Result<T> r = CacheScope.with("judge", () -> client.json(cfg.model(), system, cachedPrefix, user, type, (int) cfg.maxTokens(), cfg.effort(), cacheHint(cfg.model(), claudeCache)));
        return new Result<>(r.value(), r.usage());
    }

    /**
     * Claude 는 같은 채점에서 같은 앞부분의 호출 2개가 동시에 나가면 서로의 캐시를 못 읽고 쓰기 할증(1.25배)만 내므로 기본은 캐시 표시를 끈다.
     * 첫 호출을 먼저 보내는 채점(pair.scoring.judge-first-call-first)과 함께 켜면 쓴다. OpenAI 는 지금 그대로(null).
     */
    static ModelClient.CacheHint cacheHint(String model, boolean claudeCache) {
        return !claudeCache && "anthropic".equals(ModelClient.vendorOf(model)) ? ModelClient.CacheHint.OFF : null;
    }
}
