package com.pair.infra.ai;

import java.util.function.Supplier;

/**
 * 지금 이 스레드의 모델 호출이 어느 단계(blueprint, review, judge, agent-judge-split ...)인지 알려 주는 이름표.
 * ModelClient 의 시그니처를 바꾸지 않고 CacheTtlPolicy 가 단계별 캐시 유지 시간을 고르게 한다. 호출은 같은 스레드에서 끝나야 한다
 */
public final class CacheScope {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private CacheScope() {
    }

    public static <T> T with(String scope, Supplier<T> call) {
        String before = CURRENT.get();
        CURRENT.set(scope);
        try {
            return call.get();
        } finally {
            if (before == null) CURRENT.remove();
            else CURRENT.set(before);
        }
    }

    static String current() {
        return CURRENT.get();
    }
}
