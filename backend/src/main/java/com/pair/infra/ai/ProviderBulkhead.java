package com.pair.infra.ai;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 공급자(OpenAI, Anthropic) 하나로 동시에 나가는 모델 호출 수의 상한. 상한이 차면 자리가 날 때까지 기다리고,
 * maxWait 안에 자리가 안 나면 호출하지 않고 AiUnavailableException 으로 실패한다(429, 529 재시도가 겹쳐 더 몰리는 것을 막는다).
 * limit 가 0 이하이면 제한하지 않는다
 */
final class ProviderBulkhead {

    static final ProviderBulkhead UNLIMITED = new ProviderBulkhead("-", 0, Duration.ZERO);

    private final String name;
    private final int limit;
    private final Semaphore permits;
    private final Duration maxWait;

    ProviderBulkhead(String name, int limit, Duration maxWait) {
        this.name = name;
        this.limit = limit;
        this.permits = limit > 0 ? new Semaphore(limit, true) : null;
        this.maxWait = maxWait;
    }

    <T> T call(Supplier<T> action) {
        if (permits == null) return action.get();
        boolean got;
        try {
            got = permits.tryAcquire(maxWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiUnavailableException(name + " 모델 호출 대기 중 중단되었습니다");
        }
        if (!got) throw new AiUnavailableException(name + " 모델 동시 호출 상한(" + limit + "건)이 차서 " + maxWait.toSeconds() + "초 안에 자리가 나지 않았습니다");
        try {
            return action.get();
        } finally {
            permits.release();
        }
    }

    int available() {
        return permits == null ? Integer.MAX_VALUE : permits.availablePermits();
    }
}
