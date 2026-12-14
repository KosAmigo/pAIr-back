package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.report.dto.ReportQaResponse;
import com.pair.domain.report.service.ReportAskService;
import com.pair.domain.report.service.ReportQaAgentService;
import com.pair.domain.report.service.ReportQaMaterialService;
import com.pair.global.error.TooManyRequestsException;
import com.pair.global.security.CurrentUser;
import com.zaxxer.hikari.HikariDataSource;

/**
 * AI 호출 동안 DB 연결과 요청 스레드가 묶이는 시간의 전후 실측. 실제 AI 대신 지연을 흉내 낸 가짜를 쓴다.
 * - H19: 과제 추천(TaskSuggestionService)을 관리자 20명이 동시에 부른다. 그동안 다른 API 가 DB 연결을 얻는 데 걸리는 시간을 잰다.
 * - P1: 리포트 질문(ReportAskService)을 사용자 50명이 동시에 묻는다. 그동안 다른 요청이 요청 스레드를 얻는 데 걸리는 시간을 잰다.
 * 연결 풀은 운영 설정(docker-compose.prod.yml)과 같은 20개, 연결 대기 제한은 기본 30초다.
 * 바꾸기 전 코드(develop)에도 이 파일을 그대로 두고 돌려 비교한다. 결과는 build/ai-call-tx-measure-*.json.
 *
 * 실행(PostgreSQL 필요, PAIR_TX_MEASURE=1): ScoringBatchPostgresTest 와 같은 환경 변수.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PAIR_TX_MEASURE", matches = "1")
@Tag("slow")
class AiCallTxMeasurePostgresTest {

    /** 가짜 AI 호출 하나의 응답 시간(밀리초) */
    static final long AI_MS = Long.parseLong(System.getenv().getOrDefault("PAIR_TX_AI_MS", "10000"));
    /** 운영 연결 풀 크기 */
    static final int POOL = 20;
    static final int ADMINS = 20;
    /** 리포트 질문을 동시에 보내는 사용자 수와, 요청 스레드 풀 크기(질문이 쓸 수 있는 스레드 몫) */
    static final int ASKERS = 50;
    static final int REQUEST_THREADS = 50;

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("pair.data-dir", () -> dataDir.toString());
        r.add("spring.datasource.url", () -> System.getenv("PAIR_PG_TEST_URL"));
        r.add("spring.datasource.username", () -> System.getenv().getOrDefault("PAIR_PG_TEST_USER", "postgres"));
        r.add("spring.datasource.password", () -> System.getenv("PAIR_PG_TEST_PASSWORD"));
        r.add("spring.datasource.hikari.maximum-pool-size", () -> String.valueOf(POOL));
        r.add("pair.exam.scheduler-enabled", () -> "false");
        r.add("pair.auth.jwt.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("pair.auth.withdrawn-email.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("spring.ai.openai.api-key", () -> "");
        r.add("spring.ai.anthropic.api-key", () -> "");
        r.add("pair.report-qa.mode", () -> "on");
    }

    @Autowired TaskSuggestionService suggestions;
    @Autowired ReportAskService asks;
    @Autowired AttemptRegistryService registry;
    @Autowired com.pair.domain.auth.service.AuthService auth;
    @Autowired DataSource dataSource;
    @MockitoBean JavaMailSender mail;
    /** 실제 빈 이름이 modelClient 이고 TaskGenAiService 를 구현한다: 구현 클래스를 바꿔 끼워야 다른 빈의 주입 타입이 맞는다 */
    @MockitoBean com.pair.infra.ai.ModelClient ai;
    @MockitoBean ReportQaAgentService agent;
    @MockitoBean ReportQaMaterialService materials;

    final ObjectMapper om = new ObjectMapper();

    @Test
    void H19_과제_추천_동안_DB_연결() throws Exception {
        List<TaskSuggestionService.Suggestion> three = List.of(
                new TaskSuggestionService.Suggestion("쿠폰 할인", "쿠폰 할인 함정", "경계값", List.of("control"), "놓치기 쉽다"),
                new TaskSuggestionService.Suggestion("재고 차감", "재고 차감 함정", "적용 순서", List.of("delivery"), "놓치기 쉽다"),
                new TaskSuggestionService.Suggestion("정산 합계", "정산 합계 함정", "반올림", List.of("control"), "놓치기 쉽다"));
        when(ai.generate(any(), any(), any(), eq(TaskSuggestionService.Result.class), anyInt(), any())).thenAnswer(inv -> {
            sleep(AI_MS);
            return new TaskGenAiService.Output<>(new TaskSuggestionService.Result(null, three), 100, 100);
        });

        HikariDataSource hikari = (HikariDataSource) dataSource;
        Sampler sampler = new Sampler(hikari);
        sampler.start();
        ExecutorService pool = Executors.newFixedThreadPool(ADMINS);
        long start = System.currentTimeMillis();
        List<Future<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < ADMINS; i++) {
            long adminId = 1000 + i;
            calls.add(pool.submit(() -> suggestions.suggest(new TaskSuggestionService.Request("DEV", "", List.of()), adminId).suggestions().size()));
        }
        // 추천이 도는 동안 다른 API 가 DB 를 읽는 흉내: 0.1초마다 새 요청이 연결을 얻어 select 1 을 한다
        sleep(500);
        List<long[]> probes = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger probeFailures = new AtomicInteger();
        ExecutorService probePool = Executors.newCachedThreadPool();
        List<Future<?>> probeFutures = new ArrayList<>();
        while (calls.stream().anyMatch(f -> !f.isDone())) {
            probeFutures.add(probePool.submit(() -> {
                long t0 = System.currentTimeMillis();
                try (var con = dataSource.getConnection(); var st = con.createStatement()) {
                    st.execute("select 1");
                    probes.add(new long[] {t0 - start, System.currentTimeMillis() - t0});
                } catch (Exception e) {
                    probeFailures.incrementAndGet();
                    probes.add(new long[] {t0 - start, System.currentTimeMillis() - t0});
                }
            }));
            sleep(100);
        }
        int done = 0;
        for (Future<Integer> f : calls) if (f.get(60, TimeUnit.SECONDS) == 3) done++;
        long aiWindowMs = System.currentTimeMillis() - start;
        for (Future<?> f : probeFutures) f.get(60, TimeUnit.SECONDS);
        sampler.finish();
        pool.shutdownNow();
        probePool.shutdownNow();

        List<Long> waits = probes.stream().map(p -> p[1]).sorted().toList();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("scenario", "H19 과제 추천 " + ADMINS + "명 동시, AI 지연 " + AI_MS + "ms, 연결 풀 " + POOL);
        out.put("suggestionsDone", done);
        out.put("aiWindowMs", aiWindowMs);
        out.put("connectionSecondsDuringRun", sampler.connectionSeconds());
        out.put("maxActiveConnections", sampler.maxActive.get());
        out.put("maxThreadsWaitingForConnection", sampler.maxWaiting.get());
        out.put("otherApiProbes", waits.size());
        out.put("otherApiFailures", probeFailures.get());
        out.put("otherApiWaitP50Ms", percentile(waits, 0.5));
        out.put("otherApiWaitP95Ms", percentile(waits, 0.95));
        out.put("otherApiWaitMaxMs", waits.isEmpty() ? 0 : waits.getLast());
        out.put("otherApiDoneWithinAiWindow", probes.stream().filter(p -> p[0] + p[1] <= aiWindowMs).count());
        write("ai-call-tx-measure-h19.json", out);
        assertThat(done).isEqualTo(ADMINS);
    }

    @Test
    void P1_리포트_질문_동안_요청_스레드() throws Exception {
        Long owner = com.pair.domain.auth.AuthTestSupport.signup(auth, mail, "응시자", java.util.UUID.randomUUID() + "@pair.test").user().id();
        Attempt a = registry.save(Attempt.self(owner, 1L, "m", Instant.now()));
        long attemptId = a.getId();
        when(materials.load(anyLong(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(null);
        when(agent.ask(any(), anyString())).thenAnswer(inv -> {
            sleep(AI_MS);
            return new ReportQaResponse(ReportQaResponse.ANSWERED, "답", List.of(), null, 9L, "claude-sonnet-5-5", 1000, 100, 3, 2, 800);
        });

        ExecutorService requests = Executors.newFixedThreadPool(REQUEST_THREADS);
        long start = System.currentTimeMillis();
        AtomicLong askMs = new AtomicLong();
        AtomicInteger answered = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        AtomicLong rejectMs = new AtomicLong();
        CountDownLatch askDone = new CountDownLatch(ASKERS);
        for (int i = 0; i < ASKERS; i++) {
            CurrentUser admin = new CurrentUser(2000L + i, CurrentUser.Role.ADMIN, null);
            requests.submit(() -> {
                long t0 = System.currentTimeMillis();
                try {
                    asks.ask(admin, attemptId, "왜 이 점수예요?");
                    answered.incrementAndGet();
                    askMs.addAndGet(System.currentTimeMillis() - t0);
                } catch (TooManyRequestsException e) {
                    rejected.incrementAndGet();
                    long took = System.currentTimeMillis() - t0;
                    askMs.addAndGet(took);
                    rejectMs.addAndGet(took);
                } finally {
                    askDone.countDown();
                }
            });
        }
        // 질문이 도는 동안 다른 요청(가벼운 DB 읽기)이 같은 요청 스레드 풀에 들어온다: 접수부터 끝날 때까지 걸린 시간
        sleep(500);
        List<Long> probeMs = Collections.synchronizedList(new ArrayList<>());
        List<Future<?>> probeFutures = new ArrayList<>();
        while (askDone.getCount() > 0 || System.currentTimeMillis() - start < AI_MS + 1000) {
            long submitted = System.currentTimeMillis();
            probeFutures.add(requests.submit(() -> {
                registry.find(String.valueOf(attemptId));
                probeMs.add(System.currentTimeMillis() - submitted);
            }));
            sleep(100);
        }
        for (Future<?> f : probeFutures) f.get(120, TimeUnit.SECONDS);
        askDone.await(120, TimeUnit.SECONDS);
        long totalMs = System.currentTimeMillis() - start;
        requests.shutdownNow();

        List<Long> sorted = probeMs.stream().sorted().toList();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("scenario", "P1 리포트 질문 " + ASKERS + "명 동시, AI 지연 " + AI_MS + "ms, 요청 스레드 " + REQUEST_THREADS);
        out.put("answered", answered.get());
        out.put("rejected429", rejected.get());
        out.put("rejectAvgMs", rejected.get() == 0 ? 0 : rejectMs.get() / rejected.get());
        out.put("requestThreadSeconds", askMs.get() / 1000.0);
        out.put("otherRequests", sorted.size());
        out.put("otherRequestP50Ms", percentile(sorted, 0.5));
        out.put("otherRequestP95Ms", percentile(sorted, 0.95));
        out.put("otherRequestMaxMs", sorted.isEmpty() ? 0 : sorted.getLast());
        out.put("totalMs", totalMs);
        write("ai-call-tx-measure-p1.json", out);
        assertThat(answered.get() + rejected.get()).isEqualTo(ASKERS);
    }

    /** HikariCP 의 사용 중 연결 수를 20ms 마다 읽어 연결-초로 더한다 */
    static final class Sampler extends Thread {
        final HikariDataSource hikari;
        final AtomicInteger maxActive = new AtomicInteger();
        final AtomicInteger maxWaiting = new AtomicInteger();
        final AtomicLong activeMs = new AtomicLong();
        volatile boolean stop;

        Sampler(HikariDataSource hikari) {
            this.hikari = hikari;
            setDaemon(true);
        }

        @Override
        public void run() {
            long last = System.currentTimeMillis();
            while (!stop) {
                var mx = hikari.getHikariPoolMXBean();
                if (mx != null) {
                    int active = mx.getActiveConnections();
                    maxActive.accumulateAndGet(active, Math::max);
                    maxWaiting.accumulateAndGet(mx.getThreadsAwaitingConnection(), Math::max);
                    long now = System.currentTimeMillis();
                    activeMs.addAndGet(active * (now - last));
                    last = now;
                } else {
                    last = System.currentTimeMillis();
                }
                AiCallTxMeasurePostgresTest.sleep(20);
            }
        }

        void finish() {
            stop = true;
            try {
                join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        double connectionSeconds() {
            return activeMs.get() / 1000.0;
        }
    }

    private void write(String file, Map<String, Object> out) throws Exception {
        Files.createDirectories(Path.of("build"));
        Files.writeString(Path.of("build", file), om.writerWithDefaultPrettyPrinter().writeValueAsString(out));
        System.out.println("TX-MEASURE " + om.writeValueAsString(out));
    }

    private static long percentile(List<Long> sorted, double p) {
        if (sorted.isEmpty()) return 0;
        return sorted.get(Math.min(sorted.size() - 1, (int) Math.ceil(p * sorted.size()) - 1));
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
