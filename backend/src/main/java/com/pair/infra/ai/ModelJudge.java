package com.pair.infra.ai;

import com.pair.global.config.PairProperties;

/**
 * 채점 모델 하나(이중 채점의 한 쪽). 호출은 모두 ModelClient 를 지나가므로 회사는 모델 이름(claude-*, gpt-*)으로 정해진다.
 * label 은 화면·기록에 쓰는 이름("claude", "openai")일 뿐 호출 방법과 상관없다. 프롬프트 앞부분(cachedPrefix)은 프롬프트 캐시로 재사용한다.
 */
public record ModelJudge(String label, PairProperties.Model cfg, ModelClient client) implements Judge {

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
        ModelClient.Result<T> r = client.json(cfg.model(), system, cachedPrefix, user, type, (int) cfg.maxTokens(), cfg.effort(), cacheHint(cfg.model()));
        return new Result<>(r.value(), r.usage());
    }

    /** Claude 는 같은 채점에서 동시에 2번 불러 서로의 캐시를 못 읽고 쓰기 할증(1.25배)만 내므로 캐시 표시를 끈다. OpenAI 는 지금 그대로(null). */
    static ModelClient.CacheHint cacheHint(String model) {
        return "anthropic".equals(ModelClient.vendorOf(model)) ? ModelClient.CacheHint.OFF : null;
    }
}
