package com.pair.global.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * 호출 횟수 제한(로그인 실패, IP 제한, AI 채팅, 빌드·실행)이 같이 쓰는 이동 창 카운터.
 * 여러 키를 한 번에 확인해 모두 한도 안일 때만 함께 센다(막힌 요청은 세지 않아, 계속 눌러도 대기 시간이 늘지 않는다).
 * <p>
 * 운영(채점 큐가 켜진 서버)은 Redis 에 센다: 배포해도 횟수가 남고, 블루그린 두 서버가 같은 횟수를 본다.
 * 키마다 정렬 집합(점수 = 센 시각 ms)을 두고 확인과 추가를 Lua 스크립트 하나로 원자적으로 한다. 키는 창 길이만큼 지나면 사라진다.
 * Redis 를 못 쓰면(꺼짐, 장애) 서버 메모리에 센다: 제한이 서버별로 돌 뿐 요청은 막지 않는다(지표 pair_rate_limit_redis_up = 0).
 * 한 번 실패하면 30초 동안은 Redis 를 건너뛴다: Redis 가 응답 없이 멈췄을 때 요청마다 시간 초과를 기다리지 않게.
 * 기록 id 앞에 어디에 셌는지(r:, m:)를 붙여, 되돌릴 때 같은 곳에서 뺀다.
 */
@Component
@Slf4j
public class RateCounter {

    /** 한 번 확인한 결과. allowed 면 id 로 되돌릴 수 있고, 아니면 blocked 에 한도를 넘은 키와 다시 시도까지 남은 초가 있다 */
    public record Result(String id, Map<String, Long> blocked) {
        public boolean allowed() {
            return blocked.isEmpty();
        }

        /** 넘은 키 중 가장 오래 기다려야 하는 초 */
        public long maxWait() {
            return blocked.values().stream().mapToLong(Long::longValue).max().orElse(0);
        }
    }

    private record Mark(Instant at, String id) {}

    /** 메모리 쪽 키 하나의 기록. 키마다 창 길이가 다를 수 있어(로그인 10분, 채팅 1분) 같이 둔다 */
    private record Bucket(Duration window, Deque<Mark> marks) {}

    /** AI 채팅, 빌드·실행 제한의 창 */
    public static final Duration ONE_MINUTE = Duration.ofMinutes(1);

    /** Redis 가 실패한 뒤 다시 시도하기까지 메모리로만 세는 시간 */
    static final Duration REDIS_RETRY_AFTER = Duration.ofSeconds(30);

    /** 시험 요청이 결과를 내기 전에 다른 요청이 또 시험하지 못하게 잡아 두는 시간(시험 요청이 멈춰도 이 뒤엔 다시 시험한다) */
    static final Duration REDIS_PROBE_LEASE = Duration.ofSeconds(5);

    /** 메모리 쪽: 키가 이만큼 쌓이면 기간이 지난 기록을 쓸어 낸다 */
    private static final int SWEEP_AT = 1000;
    private static final Duration SWEEP_INTERVAL = Duration.ofMinutes(1);

    /**
     * KEYS: 키들. ARGV: 지금(ms), 창(ms), 기록 id, 키별 한도.
     * 넘은 키가 있으면 {키 순번, 가장 오래된 기록(ms), ...} 을 돌려주고 세지 않는다. 모두 한도 안이면 모든 키에 세고 빈 목록.
     */
    private static final DefaultRedisScript<List> ACQUIRE = new DefaultRedisScript<>("""
            local now = tonumber(ARGV[1])
            local win = tonumber(ARGV[2])
            local blocked = {}
            for i, key in ipairs(KEYS) do
              redis.call('ZREMRANGEBYSCORE', key, '-inf', now - win)
              if redis.call('ZCARD', key) >= tonumber(ARGV[3 + i]) then
                local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
                table.insert(blocked, i)
                table.insert(blocked, tonumber(oldest[2]))
              end
            end
            if #blocked > 0 then return blocked end
            for _, key in ipairs(KEYS) do
              redis.call('ZADD', key, now, ARGV[3])
              redis.call('PEXPIRE', key, win)
            end
            return {}
            """, List.class);

    private final Clock clock;
    private final StringRedisTemplate redis;
    private final String prefix;
    private final AtomicInteger redisUp = new AtomicInteger(1);
    /** Redis 가 죽었다고 본 동안 다음 시험 시각. 시험할 요청은 이 값을 CAS 로 미뤄 놓은 요청 하나뿐이다 */
    private final AtomicReference<Instant> redisRetryAt = new AtomicReference<>(Instant.EPOCH);
    private final Map<String, Bucket> memory = new HashMap<>();
    private Instant lastSweep = Instant.EPOCH;

    @Autowired
    public RateCounter(Clock clock, ObjectProvider<StringRedisTemplate> redis, MeterRegistry meters,
            @Value("${pair.rate-limit.redis:${pair.scoring-queue.enabled:false}}") boolean useRedis,
            @Value("${pair.env-name:local}") String env) {
        this(clock, useRedis ? redis.getIfAvailable() : null, "pair:rate:" + env + ":");
        if (this.redis != null) {
            Gauge.builder("pair_rate_limit_redis_up", redisUp, AtomicInteger::get)
                    .description("호출 횟수 제한을 Redis 에 셀 수 있는지 (1 = 됨, 0 = 서버 메모리로 세는 중)").register(meters);
        }
    }

    RateCounter(Clock clock, StringRedisTemplate redis, String prefix) {
        this.clock = clock;
        this.redis = redis;
        this.prefix = prefix;
    }

    /** 서버 메모리에만 세는 카운터(단위 테스트·Redis 없는 곳) */
    public static RateCounter memory(Clock clock) {
        return new RateCounter(clock, null, "");
    }

    /** limits(키 → 한도)를 window 안에서 함께 확인한다. 모두 한도 안이면 하나씩 센다 */
    public Result tryAcquire(Map<String, Integer> limits, Duration window) {
        Instant now = clock.instant();
        if (mayUseRedis(now)) {
            try {
                Result r = acquireRedis(limits, window, now);
                markRedis(true, null);
                return r;
            } catch (RuntimeException e) {
                markRedis(false, e);
            }
        }
        return acquireMemory(limits, window, now);
    }

    /**
     * 이 요청이 Redis 를 써도 되는가. 정상이면 모두 쓴다. 죽었다고 본 동안은 다시 시험할 때가 됐을 때 CAS 에 이긴 요청 하나만 쓰고,
     * 나머지는 시험 결과가 나올 때까지 메모리로 센다(기다림이 끝난 순간 모든 요청이 한꺼번에 죽은 Redis 를 두드리지 않게)
     */
    private boolean mayUseRedis(Instant now) {
        if (redis == null) return false;
        if (redisUp.get() == 1) return true;
        Instant retryAt = redisRetryAt.get();
        return !now.isBefore(retryAt) && redisRetryAt.compareAndSet(retryAt, now.plus(REDIS_PROBE_LEASE));
    }

    /** 센 기록을 되돌린다(예: 답을 못 받은 질문, 비밀번호와 상관없는 로그인 실패). 이미 창 밖이면 아무 일도 없다 */
    public void release(Collection<String> keys, String id) {
        if (id.startsWith("r:") && redis != null) {
            try {
                keys.forEach(k -> redis.opsForZSet().remove(prefix + k, id));
            } catch (RuntimeException e) {
                markRedis(false, e);
            }
            return;
        }
        synchronized (memory) {
            for (String key : keys) {
                Bucket b = memory.get(key);
                if (b == null) continue;
                b.marks().removeIf(m -> m.id().equals(id));
                if (b.marks().isEmpty()) memory.remove(key);
            }
        }
    }

    /** 키의 기록을 모두 지운다(예: 로그인에 성공한 사람의 실패 기록) */
    public void clear(String key) {
        if (redis != null) {
            try {
                redis.delete(prefix + key);
            } catch (RuntimeException e) {
                markRedis(false, e);
            }
        }
        synchronized (memory) {
            memory.remove(key);
        }
    }

    private Result acquireRedis(Map<String, Integer> limits, Duration window, Instant now) {
        List<String> keys = new ArrayList<>(limits.size());
        List<String> args = new ArrayList<>(limits.size() + 3);
        String id = "r:" + UUID.randomUUID();
        args.add(String.valueOf(now.toEpochMilli()));
        args.add(String.valueOf(window.toMillis()));
        args.add(id);
        List<String> names = new ArrayList<>(limits.keySet());
        for (String k : names) {
            keys.add(prefix + k);
            args.add(String.valueOf(limits.get(k)));
        }
        List<?> out = redis.execute(ACQUIRE, keys, args.toArray());
        if (out == null || out.isEmpty()) return new Result(id, Map.of());
        Map<String, Long> blocked = new LinkedHashMap<>();
        for (int i = 0; i + 1 < out.size(); i += 2) {
            String key = names.get(((Number) out.get(i)).intValue() - 1);
            blocked.put(key, waitSeconds(Instant.ofEpochMilli(((Number) out.get(i + 1)).longValue()), window, now));
        }
        return new Result(null, blocked);
    }

    private Result acquireMemory(Map<String, Integer> limits, Duration window, Instant now) {
        synchronized (memory) {
            sweep(now);
            Map<String, Long> blocked = new LinkedHashMap<>();
            for (var e : limits.entrySet()) {
                Bucket b = memory.get(e.getKey());
                if (b == null) continue;
                prune(b, now);
                if (!b.marks().isEmpty() && b.marks().size() >= e.getValue()) {
                    blocked.put(e.getKey(), waitSeconds(b.marks().peekFirst().at(), window, now));
                }
            }
            if (!blocked.isEmpty()) return new Result(null, blocked);
            String id = "m:" + UUID.randomUUID();
            limits.keySet().forEach(k -> memory.computeIfAbsent(k, x -> new Bucket(window, new ArrayDeque<>())).marks().addLast(new Mark(now, id)));
            return new Result(id, Map.of());
        }
    }

    /** 가장 오래된 기록이 창 밖으로 나갈 때까지 남은 초(올림, 최소 1) */
    private static long waitSeconds(Instant oldest, Duration window, Instant now) {
        return Math.max(1, Duration.between(now, oldest.plus(window)).toSeconds() + 1);
    }

    private static void prune(Bucket b, Instant now) {
        Deque<Mark> marks = b.marks();
        while (!marks.isEmpty() && Duration.between(marks.peekFirst().at(), now).compareTo(b.window()) >= 0) marks.pollFirst();
    }

    private void sweep(Instant now) {
        if (memory.size() < SWEEP_AT || Duration.between(lastSweep, now).compareTo(SWEEP_INTERVAL) < 0) return;
        lastSweep = now;
        memory.values().forEach(b -> prune(b, now));
        memory.values().removeIf(b -> b.marks().isEmpty());
    }

    private void markRedis(boolean ok, RuntimeException error) {
        if (!ok) redisRetryAt.set(clock.instant().plus(REDIS_RETRY_AFTER));
        int before = redisUp.getAndSet(ok ? 1 : 0);
        if (!ok && before == 1) log.warn("호출 횟수 제한을 Redis 에 셀 수 없어 서버 메모리로 셉니다(다시 되면 Redis 로): {}", error.toString());
        if (ok && before == 0) log.info("호출 횟수 제한을 다시 Redis 에 셉니다");
    }
}
