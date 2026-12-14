package com.pair.infra.ai;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Anthropic 프롬프트 캐시 표시를 단계마다 정한다(pair.ai.cache-ttl.&lt;이름&gt;: none, 5m, 1h).
 * 1h 는 쓰기가 기본 입력 단가의 2배, 5m 은 1.25배, 읽기는 둘 다 약 0.1배이고, 표시를 안 하면(none) 전부 1배다.
 * 이름은 단계 이름을 소문자로 쓴다(blueprint, writing, review, filler-review ...). 채점 판정은 judge, 에이전트는 agent-&lt;에이전트 이름&gt;, 없으면 agent.
 * <ul>
 * <li>배치 요청: 이름의 값, 없으면 전역값(pair.ai.batch-cache-ttl)</li>
 * <li>바로 호출과 에이전트 루프: direct-&lt;이름&gt;, 없으면 이름의 값(단계는 1h 를 5m 로 낮춤: 바로 호출은 앞부분을 읽을 기회가 드물다), 없으면 5m(예전 동작)</li>
 * </ul>
 */
@Component
public final class CacheTtlPolicy {

    public static final String NONE = "none";
    public static final String FIVE_MINUTES = "5m";
    public static final String ONE_HOUR = "1h";

    /** 아무 설정도 없는 정책: 예전 동작과 같다 */
    public static final CacheTtlPolicy LEGACY = new CacheTtlPolicy(Map.of());

    private final Map<String, String> byName = new HashMap<>();

    @Autowired
    public CacheTtlPolicy(Environment env) {
        this(Binder.get(env).bind("pair.ai.cache-ttl", Bindable.mapOf(String.class, String.class)).orElse(Map.of()));
    }

    CacheTtlPolicy(Map<String, String> configured) {
        configured.forEach((k, v) -> byName.put(name(k), normalize(k, v)));
    }

    /** 배치 요청의 캐시 유지 시간. fallback 은 설정이 없을 때 쓰는 전역값(pair.ai.batch-cache-ttl: 1h 면 1h, 나머지는 5m) */
    public String batch(String stage, String fallback) {
        String v = stage == null ? null : byName.get(name(stage));
        return v != null ? v : ONE_HOUR.equals(fallback) ? ONE_HOUR : FIVE_MINUTES;
    }

    /** 바로 호출(단계)의 캐시 유지 시간. scope 가 없으면 예전 동작(5m) */
    public String direct(String scope) {
        if (scope == null || scope.isBlank()) return FIVE_MINUTES;
        String name = name(scope);
        String v = byName.get("direct-" + name);
        if (v != null) return v;
        if (name.startsWith("agent")) {
            v = byName.get(name);
            if (v == null) v = byName.get("agent");
            return v == null ? FIVE_MINUTES : v;
        }
        v = byName.get(name);
        if (v == null) return FIVE_MINUTES;
        return ONE_HOUR.equals(v) ? FIVE_MINUTES : v;
    }

    private static String name(String s) {
        return s == null ? "" : s.strip().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    static String normalize(String key, String value) {
        String v = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        return switch (v) {
            case NONE, FIVE_MINUTES, ONE_HOUR -> v;
            default -> throw new IllegalArgumentException("pair.ai.cache-ttl." + key + " 은 none, 5m, 1h 중 하나여야 합니다: " + value);
        };
    }
}
