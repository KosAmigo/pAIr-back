package com.pair.domain.scoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;

import com.pair.domain.scoring.repository.PromptVersionRepository;
import com.pair.domain.scoring.repository.RubricCheckRepository;
import com.pair.domain.scoring.repository.RubricItemRepository;
import com.pair.domain.scoring.service.AdditiveRubricService;
import com.pair.domain.scoring.service.RubricService;
import com.pair.domain.scoring.service.ScoringCatalogService;

/**
 * 빈 DB 에서 서버 둘이 동시에 루브릭을 맞춰도 둘 다 성공하고 행이 하나씩인지 본다.
 * 실행(PostgreSQL 필요):
 *   docker run -d -p 55432:5432 -e POSTGRES_PASSWORD=verify -e POSTGRES_DB=pair pgvector/pgvector:pg16
 *   PAIR_PG_TEST_URL=jdbc:postgresql://localhost:55432/pair PAIR_PG_TEST_PASSWORD=verify sh gradlew test --tests '*RubricSyncPostgresTest'
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PAIR_PG_TEST_URL", matches = ".+")
@Tag("slow")
class RubricSyncPostgresTest {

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
    }

    @Autowired RubricItemRepository items;
    @Autowired RubricCheckRepository checks;
    @Autowired PromptVersionRepository versions;
    @Autowired PlatformTransactionManager tm;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean JavaMailSender mail;

    private void emptyRubric() {
        jdbc.update("DELETE FROM check_results");
        jdbc.update("DELETE FROM prompt_check_hints");
        jdbc.update("DELETE FROM rubric_checks");
        jdbc.update("DELETE FROM rubric_items");
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    @Test
    void 서버_둘이_빈_DB_에서_동시에_맞춰도_둘_다_성공하고_행은_하나씩이다() throws Exception {
        emptyRubric();
        // 서버 하나 = 인스턴스 하나(synchronized 는 인스턴스 안에서만 막는다)
        ScoringCatalogService a = new ScoringCatalogService(items, checks, versions, tm);
        ScoringCatalogService b = new ScoringCatalogService(items, checks, versions, tm);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> fa = pool.submit(() -> { go.await(); a.syncRubric(); return null; });
            Future<?> fb = pool.submit(() -> { go.await(); b.syncRubric(); return null; });
            go.countDown();
            fa.get(60, TimeUnit.SECONDS);
            fb.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("rubric_items")).isEqualTo(RubricService.ITEMS.size());
        assertThat(count("rubric_checks")).isEqualTo(RubricService.CHECKS.size() + AdditiveRubricService.all().size());
        RubricService.Check first = RubricService.CHECKS.getFirst();
        assertThat(a.checkId(RubricService.key(first))).isEqualTo(b.checkId(RubricService.key(first)));
    }

    @Test
    void 다시_맞추면_바뀐_이름_점수_순서를_코드대로_되돌린다() {
        ScoringCatalogService catalog = new ScoringCatalogService(items, checks, versions, tm);
        catalog.syncRubric();
        RubricService.Item it = RubricService.ITEMS.getFirst();
        jdbc.update("UPDATE rubric_items SET name = 'x', max_score = 1, sort_order = 99 WHERE item_key = ?", it.key());
        catalog.syncRubric();
        var row = jdbc.queryForMap("SELECT name, max_score, sort_order FROM rubric_items WHERE item_key = ?", it.key());
        assertThat(row.get("name")).isEqualTo(it.name());
        assertThat(((Number) row.get("max_score")).intValue()).isEqualTo(it.max());
        assertThat(((Number) row.get("sort_order")).intValue()).isEqualTo(0);
        assertThat(count("rubric_items")).isEqualTo(RubricService.ITEMS.size());
    }
}
