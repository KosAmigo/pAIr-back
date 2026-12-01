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
 * 실전 배치 채점의 DB 부분을 운영과 같은 Flyway 스키마(PostgreSQL)에서 확인한다:
 * V44 마이그레이션과 엔티티 일치, 열린 작업은 응시마다 하나(부분 유니크 인덱스), 행 잠금(SKIP LOCKED)으로 두 서버가 같은 작업을 못 잡음.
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
        // 끝난 작업이 있으면 같은 응시에 새로 열 수 있다
        TransactionTemplate tx = new TransactionTemplate(tm);
        tx.executeWithoutResult(s -> jobs.lockOpen(j.getId()).orElseThrow().done(Instant.now()));
        assertThat(jobs.save(new ScoringBatch(j.getAttemptId(), j.getScoringId(), Instant.now(), Instant.now().plusSeconds(600))).getId()).isNotNull();
    }

    @Test
    @SuppressWarnings("ResultOfMethodCallIgnored") // 잡고 있는 쪽은 풀어 줄 때까지만 기다리면 되고, 시간 초과해도 결과는 같다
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
            // 잠금이 풀리면 다시 잡을 수 있다
            Boolean again = tx.execute(s -> jobs.lockOpen(j.getId()).isPresent());
            assertThat(again).isTrue();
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
        judgeCalls.save(new com.pair.domain.scoring.entity.JudgeCall(j.getScoringId(), "m", 10, 5, 0, true));
        assertThat(judgeCalls.findByScoringId(j.getScoringId())).singleElement().satisfies(c -> assertThat(c.isBatch()).isTrue());
    }
}
