package com.pair.domain.scoring.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.RedisStreamCommands.XClaimOptions;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import com.pair.domain.scoring.dto.ScoringJobDto;
import com.pair.global.config.ScoringQueueProperties;

/**
 * Redis 스트림으로 만든 채점 대기열.
 * <pre>
 * {prefix}:jobs          대기·진행 중 작업 (스트림, 소비자 그룹 하나)
 * {prefix}:retry         다시 시도를 기다리는 작업 (정렬 집합, 점수 = 다시 넣을 시각)
 * {prefix}:dead          끝까지 실패한 작업 (스트림, 최근 1000건)
 * {prefix}:active:{id}   이미 대기 중이거나 채점 중인 응시 표시 (중복 방지)
 * </pre>
 * 작업자가 꺼내 가고 끝내지 않은 작업은 스트림의 "처리 중" 목록에 남아서, 서버를 다시 켜도 recoverStale 로 되살린다.
 * Redis 자체가 재시작 때 작업을 잃지 않으려면 운영 Redis 의 영속성(AOF) 설정이 필요하다.
 */
@Service
@ConditionalOnProperty(prefix = "pair.scoring-queue", name = "enabled", havingValue = "true")
@Slf4j
public class RedisScoringQueueService implements ScoringQueueService {

    private static final String GROUP = "scoring";
    private static final long DEAD_KEEP = 1000;
    private static final Duration ACTIVE_TTL = Duration.ofHours(6);

    private final StringRedisTemplate redis;
    private final StreamOperations<String, String, String> streams;
    private final String jobs;
    private final String retry;
    private final String dead;
    private final String activePrefix;
    private final Consumer consumer = Consumer.from(GROUP, "worker-" + UUID.randomUUID());
    private volatile boolean groupReady;

    public RedisScoringQueueService(StringRedisTemplate redis, ScoringQueueProperties props) {
        this.redis = redis;
        this.streams = redis.opsForStream();
        this.jobs = props.keyPrefix() + ":jobs";
        this.retry = props.keyPrefix() + ":retry";
        this.dead = props.keyPrefix() + ":dead";
        this.activePrefix = props.keyPrefix() + ":active:";
    }

    // 두 개 이상의 Redis 명령으로 이루어진 이동은 Lua 하나로 묶는다: 사이에서 죽거나 시간 초과가 나도 작업이 스트림에도 재시도 목록에도 없는데 표시만 남는 일이 없다

    /** KEYS: 표시, 스트림. ARGV: 표시 유지 초, 응시 id. 표시를 처음 둘 때만 스트림에 넣는다 */
    private static final DefaultRedisScript<Long> ENQUEUE = new DefaultRedisScript<>("""
            if redis.call('SET', KEYS[1], '1', 'NX', 'EX', ARGV[1]) then
              redis.call('XADD', KEYS[2], '*', 'attemptId', ARGV[2], 'attempt', '1')
              return 1
            end
            return 0
            """, Long.class);

    /** KEYS: 스트림, 표시. ARGV: 그룹, 메시지 id. 처리 중 목록과 스트림에서 빼고 표시를 지운다 */
    private static final DefaultRedisScript<Long> COMPLETE = new DefaultRedisScript<>("""
            if redis.call('XACK', KEYS[1], ARGV[1], ARGV[2]) == 0 then return 0 end
            redis.call('XDEL', KEYS[1], ARGV[2])
            redis.call('DEL', KEYS[2])
            return 1
            """, Long.class);

    /** KEYS: 재시도 목록, 스트림. ARGV: 멤버, 다시 넣을 시각(ms), 그룹, 메시지 id. 재시도 목록에 넣은 뒤 처리 중에서 뺀다(표시는 둔다) */
    private static final DefaultRedisScript<Long> RETRY = new DefaultRedisScript<>("""
            if redis.call('XACK', KEYS[2], ARGV[3], ARGV[4]) == 0 then return 0 end
            redis.call('ZADD', KEYS[1], ARGV[2], ARGV[1])
            redis.call('XDEL', KEYS[2], ARGV[4])
            return 1
            """, Long.class);

    /** KEYS: 죽은 작업 스트림, 스트림, 표시. ARGV: 그룹, 메시지 id, 응시 id, 시도 횟수, 오류, 실패 시각 */
    private static final DefaultRedisScript<Long> FAIL = new DefaultRedisScript<>("""
            if redis.call('XACK', KEYS[2], ARGV[1], ARGV[2]) == 0 then return 0 end
            redis.call('XADD', KEYS[1], '*', 'attemptId', ARGV[3], 'attempt', ARGV[4], 'error', ARGV[5], 'failedAt', ARGV[6])
            redis.call('XDEL', KEYS[2], ARGV[2])
            redis.call('DEL', KEYS[3])
            return 1
            """, Long.class);

    /** KEYS: 재시도 목록, 스트림. ARGV: 멤버, 응시 id, 시도 횟수. 멤버를 지운 한 곳만 스트림에 옮긴다 */
    private static final DefaultRedisScript<Long> PROMOTE = new DefaultRedisScript<>("""
            if redis.call('ZREM', KEYS[1], ARGV[1]) == 1 then
              redis.call('XADD', KEYS[2], '*', 'attemptId', ARGV[2], 'attempt', ARGV[3])
              return 1
            end
            return 0
            """, Long.class);

    /** KEYS: 스트림. ARGV: 그룹, 메시지 id, 응시 id, 다음 시도 횟수. 처리 중에서 빼고 같은 작업을 새 메시지로 다시 넣는다 */
    private static final DefaultRedisScript<Long> REQUEUE = new DefaultRedisScript<>("""
            if redis.call('XACK', KEYS[1], ARGV[1], ARGV[2]) == 0 then return 0 end
            redis.call('XDEL', KEYS[1], ARGV[2])
            redis.call('XADD', KEYS[1], '*', 'attemptId', ARGV[3], 'attempt', ARGV[4])
            return 1
            """, Long.class);

    @Override
    public boolean enqueue(String attemptId) {
        ensureGroup();
        Long added = redis.execute(ENQUEUE, List.of(activePrefix + attemptId, jobs), String.valueOf(ACTIVE_TTL.toSeconds()), attemptId);
        return Long.valueOf(1).equals(added);
    }

    @Override
    @SuppressWarnings("unchecked") // StreamOffset 가변 인자의 제네릭 배열 경고 (Spring Data 시그니처 때문)
    public Optional<ScoringJobDto> take(Duration wait) {
        ensureGroup();
        List<MapRecord<String, String, String>> records = streams.read(consumer,
                StreamReadOptions.empty().count(1).block(wait),
                StreamOffset.create(jobs, ReadOffset.lastConsumed()));
        if (records == null || records.isEmpty()) return Optional.empty();
        return Optional.of(toJob(records.getFirst()));
    }

    @Override
    public void complete(ScoringJobDto job) {
        redis.execute(COMPLETE, List.of(jobs, activePrefix + job.attemptId()), GROUP, job.messageId());
    }

    @Override
    public void retryLater(ScoringJobDto job, Duration delay) {
        // 다시 시도를 기다리는 동안에도 active 표시를 둔다. 같은 응시가 또 들어와 두 번 채점되지 않게 한다
        long readyAt = Instant.now().plus(delay).toEpochMilli();
        redis.execute(RETRY, List.of(retry, jobs), job.attemptId() + "|" + (job.attempt() + 1), String.valueOf(readyAt), GROUP, job.messageId());
    }

    @Override
    public void fail(ScoringJobDto job, String error) {
        failIfOwned(job, error);
    }

    /** 처리 중 목록에서 이 메시지를 빼는 데 성공한 한 곳만 실패 보관함에 넣는다. 넣었으면 true */
    private boolean failIfOwned(ScoringJobDto job, String error) {
        Long done = redis.execute(FAIL, List.of(dead, jobs, activePrefix + job.attemptId()), GROUP, job.messageId(), job.attemptId(), String.valueOf(job.attempt()),
                error == null ? "" : error.substring(0, Math.min(error.length(), 500)), Instant.now().toString());
        streams.trim(dead, DEAD_KEEP, true);
        return Long.valueOf(1).equals(done);
    }

    @Override
    public int promoteDue() {
        var due = redis.opsForZSet().rangeByScore(retry, 0, Instant.now().toEpochMilli());
        if (due == null || due.isEmpty()) return 0;
        int moved = 0;
        for (String member : due) {
            // 여러 서버가 동시에 돌아도 지우는 데 성공한 한 곳만 옮긴다(지우기와 넣기가 한 스크립트라 사이에서 잃지 않는다)
            int bar = member.lastIndexOf('|');
            Long done = redis.execute(PROMOTE, List.of(retry, jobs), member, member.substring(0, bar), member.substring(bar + 1));
            if (Long.valueOf(1).equals(done)) moved++;
        }
        return moved;
    }

    @Override
    public void touch(ScoringJobDto job) {
        // 자기 자신에게 다시 넘기면(XCLAIM) 처리 중 목록의 대기 시간이 0 으로 돌아간다
        streams.claim(jobs, GROUP, consumer.getName(), XClaimOptions.minIdle(Duration.ZERO).ids(RecordId.of(job.messageId())));
    }

    @Override
    @SuppressWarnings("ConstantValue") // pending 은 Redis 응답이라 파이프라인 등에서 null 일 수 있어 방어로 남긴다
    public int recoverStale(Duration idle, int maxAttempts) {
        ensureGroup();
        PendingMessages pending = streams.pending(jobs, GROUP, Range.unbounded(), 100);
        if (pending == null) return 0;
        int handled = 0;
        for (PendingMessage message : pending) {
            if (message.getElapsedTimeSinceLastDelivery().compareTo(idle) < 0) continue;
            List<MapRecord<String, String, String>> body = streams.range(jobs,
                    Range.closed(message.getId().getValue(), message.getId().getValue()));
            if (body == null || body.isEmpty()) {
                streams.acknowledge(jobs, GROUP, message.getId()); // 내용이 사라진 항목은 정리만 한다
                continue;
            }
            ScoringJobDto job = toJob(body.getFirst());
            // 여러 서버가 동시에 돌아도 처리 중 목록에서 빼는 데 성공한 한 곳만 옮긴다(나머지는 0 을 받고 넘어간다)
            boolean moved;
            if (job.attempt() >= maxAttempts) {
                moved = failIfOwned(job, "처리 중 응답이 없어 포기했습니다");
            } else {
                moved = Long.valueOf(1).equals(redis.execute(REQUEUE, List.of(jobs), GROUP, job.messageId(), job.attemptId(), String.valueOf(job.attempt() + 1)));
            }
            if (!moved) continue;
            log.warn("끝나지 않은 채점 작업을 되살렸습니다: attemptId={} attempt={}", job.attemptId(), job.attempt());
            handled++;
        }
        return handled;
    }

    private static ScoringJobDto toJob(MapRecord<String, String, String> record) {
        Map<String, String> value = record.getValue();
        return new ScoringJobDto(record.getId().getValue(), value.get("attemptId"), Integer.parseInt(value.get("attempt")));
    }

    private void ensureGroup() {
        if (groupReady) return;
        synchronized (this) {
            if (groupReady) return;
            try {
                streams.createGroup(jobs, ReadOffset.from("0"), GROUP);
            } catch (DataAccessException e) {
                if (!String.valueOf(e.getMostSpecificCause().getMessage()).contains("BUSYGROUP")) throw e;
            }
            groupReady = true;
        }
    }
}
