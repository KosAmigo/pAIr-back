package com.pair.domain.scoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.scoring.repository.CheckResultRepository;
import com.pair.domain.scoring.repository.PromptVersionRepository;
import com.pair.domain.scoring.repository.ScoringRepository;
import com.pair.domain.scoring.repository.ScoringResultRepository;
import com.pair.domain.scoring.service.AdditiveRubricService;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.ScoringCatalogService;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.ItemResult;
import com.pair.domain.scoring.service.ScoringService.JudgeUsage;
import com.pair.domain.scoring.service.ScoringService.JudgeView;
import com.pair.domain.scoring.service.TestPromptVersions;

/**
 * 가산식 채점 결과 저장을 운영과 같은 PostgreSQL 에서 확인한다. 가산식이 쓰는 check_results.status 값
 * (AWARDED, NOT_SHOWN, PARTIAL)이 CHECK 에 막혀 채점이 ERROR 로 끝났던 일을 다시 막는다(H2 는 CHECK 가 없어 못 잡는다).
 * 팀 공용 RDS 를 건드리지 않도록 PAIR_PG_TEST_URL 이 있을 때만 돌고, 빈 로컬 DB 에 마이그레이션을 새로 적용한다.
 *   docker run -d -p 55432:5432 -e POSTGRES_PASSWORD=verify -e POSTGRES_DB=pair pgvector/pgvector:pg16
 *   PAIR_PG_TEST_URL=jdbc:postgresql://localhost:55432/pair PAIR_PG_TEST_PASSWORD=verify sh gradlew test --tests '*AdditiveResultSavePostgresTest'
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PAIR_PG_TEST_URL", matches = ".+")
@Tag("slow")
class AdditiveResultSavePostgresTest {

    /** 가산식 경로가 check_results.status 에 쓰는 모든 값 */
    private static final List<String> STATUSES = List.of("AWARDED", "NOT_SHOWN", "PARTIAL", "PASSED", "DEDUCTED", "SPLIT", "NO_EVIDENCE", "SKIPPED");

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
        r.add("pair.auth.jwt.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("pair.auth.withdrawn-email.secret", () -> "dGVzdC1vbmx5LXNpZ25pbmcta2V5LTMyaXRlbXMtbG9uZw==");
        r.add("spring.ai.openai.api-key", () -> "");
        r.add("spring.ai.anthropic.api-key", () -> "");
    }

    @Autowired AuthService auth;
    @Autowired AttemptRegistryService registry;
    @Autowired ScoringResultRepository records;
    @Autowired ScoringRepository scorings;
    @Autowired CheckResultRepository results;
    @Autowired PromptVersionRepository promptVersions;
    @Autowired ScoringCatalogService catalog;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean JavaMailSender mail;

    @Test
    void 가산식_개발_결과가_운영_스키마에_저장된다() {
        saveAndCheck(true);
    }

    @Test
    void 가산식_비개발_결과가_운영_스키마에_저장된다() {
        saveAndCheck(false);
    }

    private void saveAndCheck(boolean dev) {
        catalog.syncRubric();
        Long userId = AuthTestSupport.signup(auth, mail, "응시자", UUID.randomUUID() + "@pair.test").user().id();
        Instant now = Instant.now();
        long attemptId = registry.save(Attempt.self(userId, 1L, "gpt-test", now)).getId(); // V3 기본 데이터: 과제 1
        PromptVersionStateDto v = new PromptVersionStateDto("20261204-1500_pg-additive-" + dev, "pg", null, now, null, "규칙", Map.of());
        TestPromptVersions.ensure(promptVersions, v);
        long sid = records.start(attemptId, v);

        List<Check> checks = AdditiveRubricService.checksFor(dev);
        List<CheckOutcome> outcomes = new ArrayList<>();
        for (int i = 0; i < checks.size(); i++) {
            Check c = checks.get(i);
            String status = STATUSES.get(i % STATUSES.size());
            List<JudgeView> views = c.method() == com.pair.domain.scoring.service.RubricService.Method.JUDGE
                    ? List.of(new JudgeView("claude", "haiku", false, 0, List.of(), "판정"))
                    : List.of();
            outcomes.add(new CheckOutcome(c.code(), c.label(), c.method().name(), c.points(), 0, status, List.of(), "사유", views));
        }
        List<ItemResult> items = List.of(new ItemResult("usage", "AI 활용력", 20, 10, outcomes));

        records.finish(sid, dev, true, items, List.of(new JudgeUsage("claude", "haiku", 100, 10, 0)));

        try {
            assertThat(scorings.findById(sid).orElseThrow().getStatus()).isEqualTo("DONE");
            assertThat(results.findByScoringId(sid)).hasSize(checks.size())
                    .extracting(r -> r.getStatus()).containsAll(STATUSES);
        } finally {
            // 같은 DB 를 쓰는 다른 PostgresTest(루브릭을 비우는 테스트)가 막히지 않도록 이 테스트가 만든 행을 지운다
            jdbc.update("DELETE FROM judge_verdicts WHERE result_id IN (SELECT result_id FROM check_results WHERE scoring_id = ?)", sid);
            jdbc.update("DELETE FROM check_results WHERE scoring_id = ?", sid);
            jdbc.update("DELETE FROM judge_calls WHERE scoring_id = ?", sid);
        }
    }
}
