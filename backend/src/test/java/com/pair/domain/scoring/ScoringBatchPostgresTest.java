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
