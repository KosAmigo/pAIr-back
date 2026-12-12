package com.pair.domain.scoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.scoring.entity.ScoringBatch;
import com.pair.domain.scoring.repository.JudgeCallRepository;
import com.pair.domain.scoring.repository.ScoringBatchRepository;
import com.pair.domain.scoring.repository.ScoringResultRepository;

/**
  * 실행(PostgreSQL 필요):
 *   docker run -d -p 55432:5432 -e POSTGRES_PASSWORD=verify -e POSTGRES_DB=pair pgvector/pgvector:pg16
 *   PAIR_PG_TEST_URL=jdbc:postgresql://localhost:55432/pair PAIR_PG_TEST_PASSWORD=verify sh gradlew test --tests '*PostgresTest'
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PAIR_PG_TEST_URL", matches = ".+")
@Tag("slow")
class ScoringBatchPostgresTest {

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("pair.data-dir", () -> dataDir.toString());
        r.add("spring.datasource.url", () -> System.getenv("PAIR_PG_TEST_URL"));
        r.add("spring.datasource.username", () -> System.getenv().getOrDefault("PAIR_PG_TEST_USER", "postgres"));
        r.add("spring.datasource.password", () -> System.getenv("PAIR_PG_TEST_PASSWORD"));
        r.add("pair.exam.scheduler-enabled", () -> "false");
        // application-secret.yml 이 없는 곳(worktree, CI)에서도 뜨게 시험용 서명 키를 넣는다
        r.add("pair.auth.jwt.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("pair.auth.withdrawn-email.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("spring.ai.openai.api-key", () -> "");
        r.add("spring.ai.anthropic.api-key", () -> "");
    }

    @Autowired ScoringBatchRepository jobs;
    @Autowired ScoringResultRepository records;
    @Autowired AttemptRegistryService registry;
    @Autowired JudgeCallRepository judgeCalls;
    @Autowired PlatformTransactionManager tm;
    @Autowired com.pair.domain.scoring.repository.PromptVersionRepository promptVersions;
    @Autowired com.pair.domain.auth.service.AuthService auth;
    @MockitoBean JavaMailSender mail;

    private ScoringBatch newJob() {
        Instant now = Instant.now();
        Long userId = com.pair.domain.auth.AuthTestSupport.signup(auth, mail, "응시자", java.util.UUID.randomUUID() + "@pair.test").user().id();
        Attempt a = registry.save(Attempt.self(userId, 1L, "m", now));
        PromptVersionStateDto v = new PromptVersionStateDto("20261201-0000_batch-pg", "batch-pg", null, now, null, "규칙", Map.of());
        com.pair.domain.scoring.service.TestPromptVersions.ensure(promptVersions, v);
        long sid = records.start(a.getId(), v);
        return jobs.save(new ScoringBatch(a.getId(), sid, now, now.plusSeconds(600)));
    }

    @Test
    void 열린_작업은_응시마다_하나만_저장된다() {
        ScoringBatch j = newJob();
        assertThatThrownBy(() -> jobs.save(new ScoringBatch(j.getAttemptId(), j.getScoringId(), Instant.now(), Instant.now().plusSeconds(600))))
                .isInstanceOf(DataIntegrityViolationException.class);
        TransactionTemplate tx = new TransactionTemplate(tm);
        tx.executeWithoutResult(s -> jobs.lockOpen(j.getId()).orElseThrow().done(Instant.now()));
        assertThat(jobs.save(new ScoringBatch(j.getAttemptId(), j.getScoringId(), Instant.now(), Instant.now().plusSeconds(600))).getId()).isNotNull();
    }

    @Test
    @SuppressWarnings("ResultOfMethodCallIgnored")
    void 다른_서버가_잡고_있는_작업은_건너뛴다() throws Exception {
        ScoringBatch j = newJob();
        TransactionTemplate tx = new TransactionTemplate(tm);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> first = pool.submit(() -> tx.execute(s -> {
                Optional<ScoringBatch> got = jobs.lockOpen(j.getId());
                held.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return got.isPresent();
            }));
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            Boolean second = pool.submit(() -> tx.execute(s -> jobs.lockOpen(j.getId()).isPresent())).get(10, TimeUnit.SECONDS);
            assertThat(second.booleanValue()).as("잠긴 행은 건너뛰어 빈 값").isFalse();
            release.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS).booleanValue()).isTrue();
            Boolean again = tx.execute(s -> jobs.lockOpen(j.getId()).isPresent());
            assertThat(again).isTrue();
        } finally {
            release.countDown();
        }
    }

    /** 서버 한 대가 하는 일: 열린 작업을 차례로 잠가 본다(잠긴 것은 건너뜀). 잠근 작업 id 를 돌려준다 */
    private java.util.List<Long> lockAll(java.util.List<Long> candidates) {
        java.util.List<Long> got = new java.util.ArrayList<>();
        for (Long id : candidates) jobs.lockOpen(id).ifPresent(b -> got.add(b.getId()));
        return got;
    }

    @Test
    void 두_서버가_동시에_잡아도_같은_작업을_잡지_않는다() throws Exception {
        java.util.List<Long> mine = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) mine.add(newJob().getId());
        TransactionTemplate tx = new TransactionTemplate(tm);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            // 서버 A: 앞의 두 작업만 잠근 채 트랜잭션을 연 채로 기다린다
            Future<java.util.List<Long>> a = pool.submit(() -> tx.execute(s -> {
                java.util.List<Long> got = lockAll(mine.subList(0, 2));
                held.countDown();
                try {
                    release.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return got;
            }));
            assertThat(held.await(20, TimeUnit.SECONDS)).isTrue();
            // 서버 B: 같은 네 작업을 모두 노린다. A 가 잠근 것을 기다리지 않고 바로 돌아와야 한다
            long start = System.nanoTime();
            java.util.List<Long> b = pool.submit(() -> tx.execute(s -> lockAll(mine))).get(5, TimeUnit.SECONDS);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            release.countDown();
            java.util.List<Long> aGot = a.get(20, TimeUnit.SECONDS);

            assertThat(elapsedMs).as("잠긴 행을 기다리지 않고 바로 돌아옴").isLessThan(5_000);
            assertThat(aGot).containsExactlyElementsOf(mine.subList(0, 2));
            assertThat(b).containsExactlyElementsOf(mine.subList(2, 4));
            assertThat(aGot).doesNotContainAnyElementsOf(b);
        } finally {
            release.countDown();
        }
    }

    @Test
    void 임대는_동시에_불러도_한_서버만_잡고_지나면_다른_서버가_이어받는다() throws Exception {
        ScoringBatch j = newJob();
        Instant now = Instant.now();
        int servers = 8;
        CountDownLatch go = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger wins = new java.util.concurrent.atomic.AtomicInteger();
        try (ExecutorService pool = Executors.newFixedThreadPool(servers)) {
            java.util.List<Future<?>> fs = new java.util.ArrayList<>();
            for (int i = 0; i < servers; i++) {
                fs.add(pool.submit(() -> {
                    go.await();
                    wins.addAndGet(jobs.claim(j.getId(), now, now.plusSeconds(60)));
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : fs) f.get(20, TimeUnit.SECONDS);
        }
        assertThat(wins.get()).as("동시에 8대가 불러도 하나만 1을 받는다").isEqualTo(1);
        assertThat(jobs.claim(j.getId(), now.plusSeconds(10), now.plusSeconds(70))).as("임대 중에는 못 잡는다").isZero();
        assertThat(jobs.claim(j.getId(), now.plusSeconds(61), now.plusSeconds(120))).as("임대가 지나면 이어받는다").isEqualTo(1);
        assertThat(jobs.release(j.getId())).isEqualTo(1);
        assertThat(jobs.claim(j.getId(), now, now.plusSeconds(60))).as("풀면 바로 다시 잡힌다").isEqualTo(1);
    }

    @Test
    void 임대를_잃은_서버가_늦게_저장하면_거부되고_새_주인의_상태가_남는다() {
        ScoringBatch j = newJob();
        Instant now = Instant.now();
        assertThat(jobs.claim(j.getId(), now, now.plusSeconds(60))).isEqualTo(1);
        ScoringBatch slow = jobs.findById(j.getId()).orElseThrow(); // 느린 서버가 읽은 사본
        assertThat(jobs.owned(slow.getId(), slow.getVersion())).isEqualTo(1);
        // 임대가 지나 다른 서버가 이어받고 끝까지 처리한다
        assertThat(jobs.claim(j.getId(), now.plusSeconds(61), now.plusSeconds(120))).isEqualTo(1);
        ScoringBatch fast = jobs.findById(j.getId()).orElseThrow();
        fast.done(Instant.now());
        fast.releaseLease();
        jobs.save(fast);
        // 늦게 끝난 서버: 임대 확인에서 이미 주인이 아니고, 저장도 거부된다
        assertThat(jobs.owned(slow.getId(), slow.getVersion())).isZero();
        slow.queued(2, "[]", Instant.now());
        slow.releaseLease();
        assertThatThrownBy(() -> jobs.save(slow)).isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);
        ScoringBatch back = jobs.findById(j.getId()).orElseThrow();
        assertThat(back.getStatus()).isEqualTo("DONE");
        assertThat(back.getOutbox()).isNull();
    }

    @Test
    void 끝난_작업은_임대할_수_없다() {
        ScoringBatch j = newJob();
        TransactionTemplate tx = new TransactionTemplate(tm);
        tx.executeWithoutResult(s -> jobs.lockOpen(j.getId()).orElseThrow().done(Instant.now()));
        assertThat(jobs.claim(j.getId(), Instant.now(), Instant.now().plusSeconds(60))).isZero();
    }

    @Test
    void 임대한_작업은_외부_호출을_하는_동안_행_잠금을_쥐지_않는다() throws Exception {
        ScoringBatch j = newJob();
        Instant now = Instant.now();
        assertThat(jobs.claim(j.getId(), now, now.plusSeconds(60))).isEqualTo(1);
        // 외부 호출 중이라고 보고 다른 서버가 같은 행을 확인하는 동안 기다리지 않아야 한다(트랜잭션이 이미 끝났다)
        TransactionTemplate tx = new TransactionTemplate(tm);
        long start = System.nanoTime();
        Boolean other = tx.execute(s -> jobs.lockOpen(j.getId()).isPresent());
        assertThat(other).as("임대 중에도 짧은 상태 확인은 막히지 않는다").isTrue();
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(5_000);
        ScoringBatch loaded = jobs.findById(j.getId()).orElseThrow();
        loaded.queued(1, "[]", Instant.now());
        loaded.releaseLease();
        jobs.save(loaded);
        ScoringBatch back = jobs.findById(j.getId()).orElseThrow();
        assertThat(back.getOutbox()).isEqualTo("[]");
        assertThat(back.getLeaseUntil()).isNull();
        assertThat(jobs.queued(Instant.now())).extracting(ScoringBatch::getId).contains(j.getId());
    }

    @Test
    void 배치_호출_표시와_JSON_상태가_운영_스키마에_저장된다() {
        ScoringBatch j = newJob();
        TransactionTemplate tx = new TransactionTemplate(tm);
        tx.executeWithoutResult(s -> jobs.lockOpen(j.getId()).orElseThrow()
                .collected("{\"u0-claude-1\":{\"ok\":true,\"text\":\"{}\",\"inputTokens\":1,\"outputTokens\":2,\"cachedInputTokens\":0,\"finishReason\":\"end\",\"error\":null}}"));
        ScoringBatch back = jobs.findById(j.getId()).orElseThrow();
        assertThat(back.getKnown()).contains("u0-claude-1");
        judgeCalls.save(new com.pair.domain.scoring.entity.JudgeCall(j.getScoringId(), "m", 10, 5, 0, 0, true));
        assertThat(judgeCalls.findByScoringId(j.getScoringId())).singleElement().satisfies(c -> assertThat(c.isBatch()).isTrue());
    }
}
