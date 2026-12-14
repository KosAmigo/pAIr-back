package com.pair.domain.credit;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.credit.exception.InsufficientCreditException;
import com.pair.domain.credit.service.CreditService;

/**
 * 채팅 크레딧 미리 차감(CHAT_HOLD, CHAT_REFUND)을 운영과 같은 PostgreSQL 에서 확인한다:
 * V70 이 넓힌 장부 CHECK 제약, 같은 회원의 동시 차감(잔액만큼만 통과, 음수 없음), 환불 행과 같은 차감 한 번만 환불.
 * PAIR_PG_TEST_URL 이 있을 때만 돌고, 빈 로컬 DB 에 마이그레이션을 새로 적용한다(ReportAskCreditPostgresTest 와 같은 방법).
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PAIR_PG_TEST_URL", matches = ".+")
@Tag("slow")
class ChatCreditPostgresTest {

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
    @Autowired CreditService credits;
    @Autowired PlatformTransactionManager txManager;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean JavaMailSender mail;

    private Long newUser() {
        return AuthTestSupport.signup(auth, mail, "질문자", UUID.randomUUID() + "@pair.test").user().id();
    }

    @Test
    void 같은_회원이_동시에_질문해도_잔액만큼만_미리_차감되고_음수가_되지_않는다() throws Exception {
        Long userId = newUser();
        int start = credits.balance(userId);
        int cost = credits.chatTotal(0);
        int affordable = start / cost;
        int threads = affordable + 6;
        TransactionTemplate tx = new TransactionTemplate(txManager);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Long>> results = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    go.await();
                    try {
                        return tx.execute(s -> credits.holdChat(userId, 0));
                    } catch (InsufficientCreditException e) {
                        return null;
                    }
                }));
            }
            go.countDown();
            int held = 0;
            for (Future<Long> f : results) if (f.get() != null) held++;

            assertThat(held).isEqualTo(affordable);
        } finally {
            pool.shutdownNow();
        }
        assertThat(credits.balance(userId)).isEqualTo(start - affordable * cost).isGreaterThanOrEqualTo(0);
        assertThat(jdbc.queryForObject("select count(*) from credit_ledger where user_id = ? and reason = 'CHAT_HOLD'", Integer.class, userId))
                .isEqualTo(affordable);
    }

    @Test
    void 환불_행은_PG_제약을_통과하고_같은_차감은_한_번만_돌려준다() {
        Long userId = newUser();
        int start = credits.balance(userId);
        TransactionTemplate tx = new TransactionTemplate(txManager);

        Long holdId = tx.execute(s -> credits.holdChat(userId, 2));
        assertThat(credits.balance(userId)).isEqualTo(start - credits.chatTotal(2));
        tx.executeWithoutResult(s -> credits.refundChat(userId, holdId));
        tx.executeWithoutResult(s -> credits.refundChat(userId, holdId));

        assertThat(credits.balance(userId)).isEqualTo(start);
        assertThat(jdbc.queryForObject("select count(*) from credit_ledger where user_id = ? and reason = 'CHAT_REFUND'", Integer.class, userId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select refund_of_ledger_id from credit_ledger where user_id = ? and reason = 'CHAT_REFUND'", Long.class, userId))
                .isEqualTo(holdId);
    }
}
