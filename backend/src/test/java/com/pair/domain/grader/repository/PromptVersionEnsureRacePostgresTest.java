package com.pair.domain.grader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;

import com.pair.domain.scoring.entity.PromptVersion;
import com.pair.domain.scoring.repository.PromptCheckHintRepository;
import com.pair.domain.scoring.repository.PromptVersionRepository;
import com.pair.domain.scoring.service.ScoringCatalogService;

/**
 * 서버 두 대가 같은 DB 로 동시에 뜰 때(블루그린) PromptVersionStateRepository.ensureDefaults 가 서로 부딪쳐도
 * 둘 다 예외 없이 끝나고 활성 버전이 하나만 남는지 운영과 같은 PostgreSQL 에서 확인한다.
 * 서버 둘 = 같은 빈을 따로 하나 더 만든 것(JVM 안 synchronized 는 서로 다른 서버를 막지 못한다).
 *   PAIR_PG_TEST_URL=jdbc:postgresql://localhost:55432/pair PAIR_PG_TEST_PASSWORD=verify sh gradlew test --tests '*PromptVersionEnsureRacePostgresTest'
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PAIR_PG_TEST_URL", matches = ".+")
@Tag("slow")
class PromptVersionEnsureRacePostgresTest {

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

    @Autowired PromptVersionRepository versions;
    @Autowired PromptCheckHintRepository hints;
    @Autowired ScoringCatalogService catalog;
    @Autowired PlatformTransactionManager txManager;
    @Autowired PromptVersionStateRepository store;
    @Autowired JdbcTemplate jdbc;

    @Test
    void 서버_둘이_동시에_활성을_바꿔도_둘_다_성공하고_활성은_하나다() throws Exception {
        if (versions.findFirstByNameOrderByIdAsc("race_legacy").isEmpty()) {
            versions.save(new PromptVersion("race_legacy", "옛 감점식", "", null, "감점표의 체크 항목마다 판정합니다.", false, Instant.now()));
        }
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 15; round++) {
                // 매 판: 옛 감점식 버전만 활성이고 기본 버전은 아직 없는 상태(처음 배포)에서 서버 둘이 동시에 뜬다.
                // 다른 테스트가 이미 쓴 기본 버전은 참조 때문에 못 지우므로, 지워지면 지우고 아니면 그대로 둔다
                jdbc.update("update prompt_versions set is_active = false");
                try {
                    jdbc.update("delete from prompt_check_hints where version_id in (select version_id from prompt_versions where name = ?)",
                            PromptVersionStateRepository.DEFAULT_ID);
                    jdbc.update("delete from prompt_versions where name = ?", PromptVersionStateRepository.DEFAULT_ID);
                } catch (org.springframework.dao.DataAccessException e) {
                    // 참조가 있어 못 지움: 기본 버전이 이미 있는 판으로 진행
                }
                jdbc.update("update prompt_versions set is_active = true where name = 'race_legacy'");
                PromptVersionStateRepository a = new PromptVersionStateRepository(versions, hints, catalog, txManager);
                PromptVersionStateRepository b = new PromptVersionStateRepository(versions, hints, catalog, txManager);
                CountDownLatch go = new CountDownLatch(1);
                List<Future<?>> done = new ArrayList<>();
                for (PromptVersionStateRepository server : List.of(a, b)) {
                    done.add(pool.submit(() -> {
                        go.await();
                        server.ensureDefaults();
                        return null;
                    }));
                }
                go.countDown();
                for (Future<?> f : done) f.get(); // 하나라도 예외면 여기서 실패한다(서버가 못 뜨는 경우)

                assertThat(jdbc.queryForObject("select count(*) from prompt_versions where is_active", Integer.class)).isEqualTo(1);
                assertThat(store.activeId()).isEqualTo(PromptVersionStateRepository.DEFAULT_ID);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
