package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import javax.sql.DataSource;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.scoring.entity.ScoringBatch;
import com.pair.domain.scoring.repository.ScoringBatchRepository;
import com.pair.domain.scoring.repository.ScoringResultRepository;
import com.pair.infra.ai.BatchClient;
import com.pair.infra.ai.Judge;

/**
 * 배치 채점 전후 실측(구조 측정). 실제 AI 대신 지연을 흉내 낸 배치 API로, 응시 N건을 마감 때 한꺼번에 채점시킨다.
 * 세는 것: 배치 만들기 호출 수, 상태 확인 호출 수, 행 잠금 트랜잭션이 외부 호출을 기다린 시간(idle in transaction), 전체 완료 시간.
 * 바꾸기 전 코드(perf/prompt-caching)에도 이 파일을 그대로 두고 돌려서 비교한다. 결과는 build/batch-scoring-measure.json.
 *
 * 실행(PostgreSQL 필요, PAIR_BATCH_MEASURE=1): ScoringBatchPostgresTest 와 같은 환경 변수.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PAIR_BATCH_MEASURE", matches = "1")
@Tag("slow")
class ScoringBatchMeasurePostgresTest {

    static final int ATTEMPTS = Integer.getInteger("pair.measure.attempts", 10);
    /** 요청 5건짜리 단계 하나(채점 판정 한 응시분을 줄여 흉내) */
    static final int REQUESTS_PER_ATTEMPT = 5;
    /** 배치 API 호출 하나의 응답 시간(밀리초) */
    static final long API_LATENCY_MS = 1500;
    /** 배치를 만든 뒤 끝날 때까지(밀리초) */
    static final long BATCH_RUN_MS = 20_000;
    /** 리포트 만들기(샌드박스, 요약 호출 등)에 걸리는 시간(밀리초) */
    static final long REPORT_MS = 1500;

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("pair.data-dir", () -> dataDir.toString());
        r.add("spring.datasource.url", () -> System.getenv("PAIR_PG_TEST_URL"));
        r.add("spring.datasource.username", () -> System.getenv().getOrDefault("PAIR_PG_TEST_USER", "postgres"));
        r.add("spring.datasource.password", () -> System.getenv("PAIR_PG_TEST_PASSWORD"));
        r.add("pair.exam.scheduler-enabled", () -> "false");
        r.add("pair.auth.jwt.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("pair.auth.withdrawn-email.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("spring.ai.openai.api-key", () -> "");
        r.add("spring.ai.anthropic.api-key", () -> "");
        r.add("pair.scoring.live-batch.collect-seconds", () -> "5"); // 운영 기본 60초를 20초 배치 시간에 맞춰 줄임
        r.add("pair.scoring.live-batch.poll-interval-ms", () -> "3600000"); // 스케줄러가 끼어들지 않게: tick 은 테스트가 부른다
    }

    @Autowired ScoringBatchService svc;
    @Autowired ScoringBatchRepository jobs;
    @Autowired ScoringResultRepository records;
    @Autowired AttemptRegistryService registry;
    @Autowired com.pair.domain.scoring.repository.PromptVersionRepository promptVersions;
    @Autowired com.pair.domain.auth.service.AuthService auth;
    @Autowired DataSource dataSource;
    @MockitoBean JavaMailSender mail;
    @MockitoBean ScoringService scoring;
    @MockitoBean BatchClient batch;

    final AtomicInteger creates = new AtomicInteger();
    final AtomicInteger statuses = new AtomicInteger();
    final AtomicInteger resultCalls = new AtomicInteger();
    final Map<String, Long> createdAt = new ConcurrentHashMap<>();
    final Map<String, List<String>> idsOfBatch = new ConcurrentHashMap<>();

    @Test
    void 마감_때_응시_여러_건을_채점한다() throws Exception {
        Instant now = Instant.now();
        PromptVersionStateDto v = new PromptVersionStateDto("20261212-0000_measure", "measure", null, now, null, "규칙", Map.of());
        com.pair.domain.scoring.service.TestPromptVersions.ensure(promptVersions, v);
        when(scoring.defaultOptions()).thenReturn(new ScoringService.Options(v, 1));
        Judge claude = new Judge() {
            public String name() { return "claude"; }
            public String model() { return "claude-test"; }
            public <T> Result<T> judge(String s, String p, String u, Class<T> t) { return null; }
        };
        when(scoring.evaluate(any(), anyString(), any(), any(ScoringService.Calls.class))).thenAnswer(inv -> {
            ScoringService.Calls c = inv.getArgument(3);
            for (int i = 1; i <= REQUESTS_PER_ATTEMPT; i++) c.judge(claude, i, "sys", "prefix", "body");
            return Map.of();
        });
        org.mockito.Mockito.doAnswer(inv -> {
            sleep(REPORT_MS);
            return null;
        }).when(scoring).scoreWith(anyLong(), anyString(), any(), any(), any());
        when(batch.anthropicCreate(anyList())).thenAnswer(inv -> {
            sleep(API_LATENCY_MS);
            String id = "msgbatch_" + creates.incrementAndGet();
            createdAt.put(id, System.currentTimeMillis());
            List<BatchClient.Req> reqs = inv.getArgument(0);
            idsOfBatch.put(id, reqs.stream().map(BatchClient.Req::customId).toList());
            return id;
        });
        when(batch.anthropicStatus(anyString())).thenAnswer(inv -> {
            sleep(API_LATENCY_MS);
            statuses.incrementAndGet();
            String id = inv.getArgument(0);
            boolean done = System.currentTimeMillis() - createdAt.get(id) >= BATCH_RUN_MS;
            return new BatchClient.Status(done ? "ended" : "in_progress", done, done ? id : null, null, null, "라벨", 0, 1);
        });
        ObjectMapper om = new ObjectMapper();
        JsonNode ok = om.readTree("{\"type\":\"succeeded\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"{}\"}],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}}");
        when(batch.anthropicResults(anyString())).thenAnswer(inv -> {
            sleep(API_LATENCY_MS);
            resultCalls.incrementAndGet();
            Map<String, JsonNode> out = new java.util.LinkedHashMap<>();
            for (String id : idsOfBatch.get(inv.<String>getArgument(0))) out.put(id, ok);
            return out;
        });

        // DB 는 다른 Postgres 테스트와 같이 쓴다. 그쪽이 남긴 대기 작업이 이 측정의 tick 에 같이 잡히면 숫자가 섞이므로 먼저 끝난 것으로 돌린다
        new org.springframework.jdbc.core.JdbcTemplate(dataSource)
                .update("update scoring_batches set status = ? where status = ?", ScoringBatch.FAILED, ScoringBatch.WAITING);
        List<Long> jobIds = new ArrayList<>();
        for (int i = 0; i < ATTEMPTS; i++) {
            Long userId = com.pair.domain.auth.AuthTestSupport.signup(auth, mail, "응시자", java.util.UUID.randomUUID() + "@pair.test").user().id();
            Attempt a = registry.save(Attempt.self(userId, 1L, "m", now));
            long sid = records.start(a.getId(), v);
            jobIds.add(jobs.save(new ScoringBatch(a.getId(), sid, now, now.plusSeconds(1800))).getId());
        }

        // 서버 쪽에서 잠금 트랜잭션이 외부 호출을 기다린 시간: idle in transaction 상태의 연결을 100ms 마다 센다
        AtomicLong idleSamples = new AtomicLong();
        AtomicInteger maxIdle = new AtomicInteger();
        AtomicLong maxXactMs = new AtomicLong();
        AtomicInteger stop = new AtomicInteger();
        Thread sampler = new Thread(() -> {
            try (var con = dataSource.getConnection(); var st = con.createStatement()) {
                while (stop.get() == 0) {
                    try (var rs = st.executeQuery("select count(*), coalesce(max(extract(epoch from now() - xact_start)), 0) from pg_stat_activity "
                            + "where datname = current_database() and state = 'idle in transaction' and pid <> pg_backend_pid()")) {
                        rs.next();
                        int n = rs.getInt(1);
                        idleSamples.addAndGet(n);
                        maxIdle.accumulateAndGet(n, Math::max);
                        maxXactMs.accumulateAndGet((long) (rs.getDouble(2) * 1000), Math::max);
                    }
                    sleep(100);
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        sampler.setDaemon(true);
        sampler.start();

        long start = System.currentTimeMillis();
        Map<Long, Long> doneAt = new java.util.TreeMap<>();
        int ticks = 0;
        while (doneAt.size() < jobIds.size() && System.currentTimeMillis() - start < 180_000) {
            svc.tick();
            ticks++;
            for (Long id : jobIds) {
                if (!doneAt.containsKey(id) && ScoringBatch.DONE.equals(jobs.findById(id).orElseThrow().getStatus())) doneAt.put(id, System.currentTimeMillis() - start);
            }
            sleep(1000);
        }
        stop.set(1);
        sampler.join(5000);
        long total = System.currentTimeMillis() - start;

        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("attempts", ATTEMPTS);
        out.put("allDone", doneAt.size() == jobIds.size());
        out.put("batchCreateCalls", creates.get());
        out.put("statusCalls", statuses.get());
        out.put("resultCalls", resultCalls.get());
        out.put("totalMs", total);
        out.put("avgDoneMs", doneAt.values().stream().mapToLong(Long::longValue).average().orElse(0));
        out.put("lastDoneMs", doneAt.values().stream().mapToLong(Long::longValue).max().orElse(0));
        out.put("ticks", ticks);
        out.put("maxIdleInTxConnections", maxIdle.get());
        out.put("idleInTxConnectionSeconds", idleSamples.get() * 0.1);
        out.put("maxTxAgeMs", maxXactMs.get());
        Files.writeString(Path.of("build", "batch-scoring-measure.json"), om.writerWithDefaultPrettyPrinter().writeValueAsString(out));
        System.out.println("BATCH-MEASURE " + om.writeValueAsString(out));
        assertThat(doneAt).hasSize(ATTEMPTS);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
