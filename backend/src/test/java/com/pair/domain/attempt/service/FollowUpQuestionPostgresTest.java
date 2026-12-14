package com.pair.domain.attempt.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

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

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.FollowUpMetaDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.task.repository.TaskDefRepository;

/**
 * 후속 질문 저장(JSONB 칸 4개, 행 잠금 뒤 한 번만 채우기)을 운영과 같은 Flyway 스키마(PostgreSQL)에서 확인한다.
 * PAIR_PG_TEST_URL 이 있을 때만 돈다(CheckpointRollbackPostgresTest 와 같은 방식).
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PAIR_PG_TEST_URL", matches = ".+")
@Tag("slow")
class FollowUpQuestionPostgresTest {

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

    @Autowired AttemptStateRepository store;
    @Autowired AttemptRegistryService registry;
    @Autowired TaskDefRepository tasks;
    @Autowired AuthService auth;
    @Autowired FollowUpQuestionService followUps;
    @MockitoBean JavaMailSender mail;

    @Test
    void 질문과_부가_정보를_한_번만_채우고_고정_질문_대체도_저장된다() {
        Long userId = AuthTestSupport.signup(auth, mail, "응시자", UUID.randomUUID() + "@pair.test").user().id();
        Attempt r = registry.save(Attempt.self(userId, 1L, "gpt-test", Instant.now()));
        String id = String.valueOf(r.getId());
        AttemptStateDto a = new AttemptStateDto(id, "order-deadlock", "openai", "gpt-test", r.getStartedAt(), null, null, null,
                AttemptStateDto.Status.SOLVING, List.of(), null, null);
        store.create(a, tasks.visibleFiles("order-deadlock"));
        store.save(a.withSubmitted(Instant.now().minusSeconds(120)));

        var built = new FollowUpQuestionService.Built(List.of("#T02 결정 질문", "확인 질문", "한계 질문"),
                List.of(new FollowUpMetaDto("DECISION", 2, "AI 제안", true), new FollowUpMetaDto("CHECK", null, null, true),
                        FollowUpMetaDto.fixed("LIMIT")), "claude-haiku-5-5", 321, 45);
        assertThat(followUps.fill(r.getId(), built)).isTrue();
        assertThat(followUps.fill(r.getId(), built)).isFalse();

        AttemptStateDto b = store.load(id);
        assertThat(b.followUpQuestions()).containsExactly("#T02 결정 질문", "확인 질문", "한계 질문");
        assertThat(b.followUpMeta()).extracting(FollowUpMetaDto::kind).containsExactly("DECISION", "CHECK", "LIMIT");
        assertThat(b.followUpMeta().getFirst().quote()).isEqualTo("AI 제안");

        // 질문이 없는 옛 후속 질문 단계 응시는 읽을 때 고정 질문으로 채운다
        Attempt old = registry.save(Attempt.self(userId, 1L, "gpt-test", Instant.now()));
        String oldId = String.valueOf(old.getId());
        AttemptStateDto oa = new AttemptStateDto(oldId, "order-deadlock", "openai", "gpt-test", old.getStartedAt(), null, null, null,
                AttemptStateDto.Status.SOLVING, List.of(), null, null);
        store.create(oa, tasks.visibleFiles("order-deadlock"));
        store.save(oa.withSubmitted(Instant.now().minusSeconds(120)));
        AttemptStateDto filled = followUps.ensureQuestions(store.load(oldId)).attempt();
        assertThat(filled.followUpQuestions()).isEqualTo(tasks.get("order-deadlock").followUps());
        assertThat(filled.followUpMeta()).allMatch(m -> !m.generated());
    }
}
