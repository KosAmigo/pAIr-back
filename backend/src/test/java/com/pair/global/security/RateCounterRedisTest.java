package com.pair.global.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.pair.domain.attempt.service.RunRateLimitServiceTest;

/**
 * 실제 Redis 로 호출 횟수 카운터를 확인한다. 로컬 Redis(docker compose --profile redis up -d)가 없으면 건너뛴다(CI 에는 Redis 서비스 컨테이너가 있어 돈다).
 * 테스트마다 따로 만든 키 접두어를 쓰고 끝나면 지운다.
 */
@Tag("slow")
class RateCounterRedisTest {

    private final RunRateLimitServiceTest.MutableClock clock = new RunRateLimitServiceTest.MutableClock();
    private LettuceConnectionFactory factory;
    private StringRedisTemplate redis;
    private String prefix;
    private RateCounter blue;
    private RateCounter green;

    @BeforeEach
    void setUp() {
        String host = System.getenv().getOrDefault("PAIR_REDIS_HOST", "localhost");
        factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, 6379));
        factory.afterPropertiesSet();
        boolean reachable;
        try {
            factory.getConnection().ping();
            reachable = true;
        } catch (RuntimeException e) {
            reachable = false;
        }
        if (!reachable) factory.destroy();
        assumeTrue(reachable, "Redis 에 연결할 수 없어 건너뜁니다");
        redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();
        prefix = "pair-test:" + UUID.randomUUID() + ":";
        // 블루그린 두 서버: 같은 Redis, 같은 접두어
        blue = new RateCounter(clock, redis, prefix);
        green = new RateCounter(clock, redis, prefix);
    }

    @AfterEach
    void tearDown() {
        if (redis == null) return;
        Set<String> keys = redis.keys(prefix + "*");
        if (!keys.isEmpty()) redis.delete(keys);
        factory.destroy();
    }

    private static Map<String, Integer> limits(Object... keyAndLimit) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int i = 0; i < keyAndLimit.length; i += 2) m.put((String) keyAndLimit[i], (Integer) keyAndLimit[i + 1]);
        return m;
    }

    @Test
    void 두_서버가_같은_횟수를_보고_막힌_요청은_세지_않는다() {
        Map<String, Integer> both = limits("user", 2, "all", 3);
        RateCounter.Result first = blue.tryAcquire(both, RateCounter.ONE_MINUTE);
        assertThat(first.allowed()).isTrue();
        assertThat(first.id()).startsWith("r:");
        assertThat(green.tryAcquire(both, RateCounter.ONE_MINUTE).allowed()).isTrue();

        RateCounter.Result blocked = blue.tryAcquire(both, RateCounter.ONE_MINUTE);
        assertThat(blocked.blocked()).containsOnlyKeys("user");
        assertThat(blocked.maxWait()).isEqualTo(61);
        assertThat(green.tryAcquire(limits("other", 2, "all", 3), RateCounter.ONE_MINUTE).allowed()).isTrue();
        assertThat(blue.tryAcquire(limits("other", 2, "all", 3), RateCounter.ONE_MINUTE).blocked()).containsOnlyKeys("all");

        clock.advance(Duration.ofSeconds(60));
        assertThat(green.tryAcquire(both, RateCounter.ONE_MINUTE).allowed()).isTrue();
    }

    @Test
    void 되돌리기와_지우기가_다른_서버에도_보이고_키는_창이_지나면_사라진다() {
        Map<String, Integer> one = limits("k", 1);
        String id = blue.tryAcquire(one, RateCounter.ONE_MINUTE).id();
        assertThat(green.tryAcquire(one, RateCounter.ONE_MINUTE).allowed()).isFalse();

        green.release(List.of("k"), id);
        assertThat(blue.tryAcquire(one, RateCounter.ONE_MINUTE).allowed()).isTrue();
        blue.clear("k");
        assertThat(green.tryAcquire(one, RateCounter.ONE_MINUTE).allowed()).isTrue();

        Long ttl = redis.getExpire(prefix + "k");
        assertThat(ttl).isBetween(1L, 60L);
    }
}
