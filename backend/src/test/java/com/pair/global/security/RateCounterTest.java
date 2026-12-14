package com.pair.global.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.pair.domain.attempt.service.RunRateLimitServiceTest;

/** 호출 횟수 카운터(메모리 쪽)와, Redis 를 못 쓸 때 메모리로 넘어가는지 */
class RateCounterTest {

    private final RunRateLimitServiceTest.MutableClock clock = new RunRateLimitServiceTest.MutableClock();
    private final RateCounter counter = RateCounter.memory(clock);

    private static Map<String, Integer> limits(Object... keyAndLimit) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int i = 0; i < keyAndLimit.length; i += 2) m.put((String) keyAndLimit[i], (Integer) keyAndLimit[i + 1]);
        return m;
    }

    @Test
    void 여러_키를_함께_보고_하나라도_넘으면_세지_않는다() {
        Map<String, Integer> both = limits("user", 2, "all", 3);
        assertThat(counter.tryAcquire(both, RateCounter.ONE_MINUTE).allowed()).isTrue();
        assertThat(counter.tryAcquire(both, RateCounter.ONE_MINUTE).allowed()).isTrue();

        RateCounter.Result blocked = counter.tryAcquire(both, RateCounter.ONE_MINUTE);
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.blocked()).containsOnlyKeys("user");
        assertThat(blocked.maxWait()).isEqualTo(61);
        // 막힌 요청은 세지 않았으므로 전체 한도에는 아직 한 자리가 있다
        assertThat(counter.tryAcquire(limits("other", 2, "all", 3), RateCounter.ONE_MINUTE).allowed()).isTrue();
        assertThat(counter.tryAcquire(limits("other", 2, "all", 3), RateCounter.ONE_MINUTE).blocked()).containsOnlyKeys("all");

        clock.advance(Duration.ofSeconds(60));
        assertThat(counter.tryAcquire(both, RateCounter.ONE_MINUTE).allowed()).isTrue();
    }

    @Test
    void 되돌리면_그_기록만_빠지고_지우면_키가_비워진다() {
        Map<String, Integer> one = limits("k", 1);
        String id = counter.tryAcquire(one, RateCounter.ONE_MINUTE).id();
        assertThat(id).startsWith("m:");
        assertThat(counter.tryAcquire(one, RateCounter.ONE_MINUTE).allowed()).isFalse();

        counter.release(List.of("k"), id);
        assertThat(counter.tryAcquire(one, RateCounter.ONE_MINUTE).allowed()).isTrue();

        counter.clear("k");
        assertThat(counter.tryAcquire(one, RateCounter.ONE_MINUTE).allowed()).isTrue();
    }

    @Test
    void 정리할_때_키마다_자기_창으로_정리한다() {
        // 긴 창(10분) 기록 하나를 남긴 뒤 짧은 창(1분) 키를 많이 만들어 정리를 일으켜도 긴 창 기록은 살아 있다
        Map<String, Integer> login = limits("login", 1);
        counter.tryAcquire(login, Duration.ofMinutes(10));
        clock.advance(Duration.ofMinutes(2));
        for (int i = 0; i < 1001; i++) counter.tryAcquire(limits("chat:" + i, 5), RateCounter.ONE_MINUTE);
        clock.advance(Duration.ofMinutes(2));
        counter.tryAcquire(limits("chat:x", 5), RateCounter.ONE_MINUTE);
        assertThat(counter.tryAcquire(login, Duration.ofMinutes(10)).allowed()).isFalse();
    }

    @Test
    void Redis_가_죽은_뒤_다시_시도할_때는_한_요청만_시험한다() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        // execute 를 부르면 느리게 실패하는 Redis(가변 인자 매칭을 피해 기본 응답으로 처리)
        StringRedisTemplate template = org.mockito.Mockito.mock(StringRedisTemplate.class, inv -> {
            if (!inv.getMethod().getName().equals("execute")) return null;
            calls.incrementAndGet();
            Thread.sleep(150); // 응답이 느린 Redis: 다른 요청이 겹치는 동안 시험 요청이 기다린다
            throw new IllegalStateException("redis down");
        });
        RateCounter counter = new RateCounter(clock, template, "pair:rate:test:");
        Map<String, Integer> one = limits("k", 100);
        counter.tryAcquire(one, RateCounter.ONE_MINUTE); // 첫 실패: 여기서부터 Redis 를 건너뛴다
        assertThat(calls.get()).isEqualTo(1);

        clock.advance(RateCounter.REDIS_RETRY_AFTER.plusSeconds(1));
        int threads = 20;
        var start = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        try {
            List<java.util.concurrent.Future<?>> done = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                done.add(pool.submit(() -> {
                    start.await();
                    counter.tryAcquire(one, RateCounter.ONE_MINUTE);
                    return null;
                }));
            }
            start.countDown();
            for (var f : done) f.get();
        } finally {
            pool.shutdownNow();
        }

        // 기다림이 끝난 순간 20개 요청이 한꺼번에 Redis 를 두드리지 않고, 시험 요청 하나만 보낸다
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void Redis_에_못_붙으면_메모리로_센다() {
        // 열려 있지 않은 포트: 연결이 곧바로 거절된다
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", 1));
        factory.afterPropertiesSet();
        try {
            var template = new StringRedisTemplate(factory);
            template.afterPropertiesSet();
            RateCounter withDeadRedis = new RateCounter(clock, template, "pair:rate:test:");
            Map<String, Integer> one = limits("k", 1);
            RateCounter.Result first = withDeadRedis.tryAcquire(one, RateCounter.ONE_MINUTE);
            assertThat(first.allowed()).isTrue();
            assertThat(first.id()).startsWith("m:");
            assertThat(withDeadRedis.tryAcquire(one, RateCounter.ONE_MINUTE).allowed()).isFalse();
            withDeadRedis.release(List.of("k"), first.id());
            assertThat(withDeadRedis.tryAcquire(one, RateCounter.ONE_MINUTE).allowed()).isTrue();
            // 실패 뒤 30초는 Redis 를 건너뛰고(요청마다 연결을 기다리지 않는다), 지나면 다시 시도한다(여전히 죽어 있어 메모리로)
            clock.advance(RateCounter.REDIS_RETRY_AFTER.plusSeconds(61));
            assertThat(withDeadRedis.tryAcquire(one, RateCounter.ONE_MINUTE).id()).startsWith("m:");
        } finally {
            factory.destroy();
        }
    }
}
