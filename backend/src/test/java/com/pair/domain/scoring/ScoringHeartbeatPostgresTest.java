package com.pair.domain.scoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.scoring.entity.Scoring;
import com.pair.domain.scoring.repository.PromptVersionRepository;
import com.pair.domain.scoring.repository.ScoringRepository;
import com.pair.domain.scoring.repository.ScoringResultRepository;
import com.pair.domain.scoring.service.ScoringService;
import com.pair.domain.scoring.service.TestPromptVersions;

import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;

/**
 * V45(채점 생존 신호 컬럼, shedlock 표)를 운영과 같은 PostgreSQL 에서 확인한다: 엔티티-스키마 일치(validate),
 * 채점 맡기의 행 잠금(SELECT … FOR UPDATE)과 생존 신호·끊긴 채점 닫기, DB 시각을 쓰는 ShedLock 잠금.
 * 팀 공용 RDS 를 건드리지 않도록 PAIR_PG_TEST_URL 이 있을 때만 돌고, 빈 로컬 DB 에 마이그레이션을 새로 적용한다.
 *   docker run -d -p 55432:5432 -e POSTGRES_PASSWORD=verify -e POSTGRES_DB=pair pgvector/pgvector:pg16
 *   PAIR_PG_TEST_URL=jdbc:postgresql://localhost:55432/pair PAIR_PG_TEST_PASSWORD=verify sh gradlew test --tests '*ScoringHeartbeatPostgresTest'
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PAIR_PG_TEST_URL", matches = ".+")
@Tag("slow")
class ScoringHeartbeatPostgresTest {

    @TempDir
    static Path dataDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("pair.data-dir", () -> dataDir.toString());
        r.add("spring.datasource.url", () -> System.getenv("PAIR_PG_TEST_URL"));
        r.add("spring.datasource.username", () -> System.getenv().getOrDefault("PAIR_PG_TEST_USER", "postgres"));
        r.add("spring.datasource.password", () -> System.getenv("PAIR_PG_TEST_PASSWORD"));
        r.add("pair.exam.scheduler-enabled", () -> "false");
        r.add("pair.scoring.recovery-enabled", () -> "false");
        r.add("pair.auth.jwt.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw=="); // 테스트용 임의 키
        r.add("pair.auth.withdrawn-email.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("spring.ai.openai.api-key", () -> "");
        r.add("spring.ai.anthropic.api-key", () -> "");
    }

    @Autowired AuthService auth;
    @Autowired AttemptRegistryService registry;
    @Autowired ScoringResultRepository records;
    @Autowired ScoringRepository scorings;
    @Autowired PromptVersionRepository promptVersions;
    @Autowired LockProvider locks;
    @Autowired JdbcTemplate jdbc;
    @Value("${pair.env-name:local}") String env;
    @MockitoBean JavaMailSender mail;

    @Test
    void 채점_맡기와_생존_신호가_운영_스키마에서_돈다() {
        Long userId = AuthTestSupport.signup(auth, mail, "응시자", UUID.randomUUID() + "@pair.test").user().id();
        Instant now = Instant.now();
        Attempt a = Attempt.self(userId, 1L, "gpt-test", now.minusSeconds(3600)); // V3 기본 데이터: 과제 1
        a.sync(AttemptStateDto.Status.SCORING, now.minusSeconds(600), now.minusSeconds(300));
        long attemptId = registry.save(a).getId();
        PromptVersionStateDto v = new PromptVersionStateDto("20261201-0900_pg-claim", "pg", null, now, null, "규칙", Map.of());
        TestPromptVersions.ensure(promptVersions, v);
        long versionId = records.versionId(v);

        long first = records.claim(attemptId, versionId, "prod:aaaa", ScoringService.STALE_AFTER).orElseThrow();
        assertThat(records.claim(attemptId, versionId, "prod:bbbb", ScoringService.STALE_AFTER)).isEmpty();
        assertThat(records.heartbeat("prod:aaaa")).isEqualTo(1);

        // 생존 신호가 끊기면 다른 서버가 닫고 맡는다
        jdbc.update("update scorings set heartbeat_at = now() - interval '3 minutes' where scoring_id = ?", first);
        Instant limit = Instant.now().minus(ScoringService.STALE_AFTER);
        assertThat(scorings.findStaleRunning(limit)).extracting(Scoring::getId).contains(first);
        long second = records.claim(attemptId, versionId, "prod:bbbb", ScoringService.STALE_AFTER).orElseThrow();
        assertThat(scorings.findById(first).orElseThrow().getStatus()).isEqualTo("ERROR");
        assertThat(scorings.closeStale(second, limit, ScoringResultRepository.STALE, Instant.now())).isZero(); // 살아 있는 채점은 닫지 않는다
    }

    @Test
    void ShedLock_잠금은_DB_시각으로_한_번에_하나만_잡힌다() {
        String name = "pg-test-" + UUID.randomUUID().toString().substring(0, 8);
        LockConfiguration config = new LockConfiguration(Instant.now(), name, Duration.ofMinutes(1), Duration.ZERO);

        SimpleLock lock = locks.lock(config).orElseThrow();
        assertThat(locks.lock(config)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from shedlock where name = ?", Integer.class, env + ":" + name)).isEqualTo(1);
        lock.unlock();
        locks.lock(config).orElseThrow().unlock();
    }
}
