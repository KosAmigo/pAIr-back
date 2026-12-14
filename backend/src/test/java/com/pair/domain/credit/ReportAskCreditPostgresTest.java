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
 * 근거 질문 크레딧(REPORT_ASK, REPORT_ASK_REFUND)을 운영과 같은 PostgreSQL 에서 확인한다:
 * V67 이 바꾼 장부 CHECK 제약, 같은 회원의 동시 차감(잔액이 음수가 되지 않는다), 환불 행.
 * PAIR_PG_TEST_URL 이 있을 때만 돌고, 빈 로컬 DB 에 마이그레이션을 새로 적용한다.
 *   docker run -d -p 55432:5432 -e POSTGRES_PASSWORD=verify -e POSTGRES_DB=pair pgvector/pgvector:pg16
 *   PAIR_PG_TEST_URL=jdbc:postgresql://localhost:55432/pair PAIR_PG_TEST_PASSWORD=verify sh gradlew test --tests '*ReportAskCreditPostgresTest'
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PAIR_PG_TEST_URL", matches = ".+")
@Tag("slow")
class ReportAskCreditPostgresTest {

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
    void 같은_회원이_동시에_질문해도_잔액만큼만_차감되고_음수가_되지_않는다() throws Exception {
        Long userId = newUser();
        int start = credits.balance(userId);
        int cost = credits.reportAskCost();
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
                        return tx.execute(s -> credits.chargeReportAsk(userId));
                    } catch (InsufficientCreditException e) {
                        return null;
                    }
                }));
            }
            go.countDown();
            int charged = 0;
            for (Future<Long> f : results) if (f.get() != null) charged++;

            assertThat(charged).isEqualTo(affordable);
        } finally {
            pool.shutdownNow();
        }
        assertThat(credits.balance(userId)).isEqualTo(start - affordable * cost).isGreaterThanOrEqualTo(0);
        assertThat(jdbc.queryForObject("select count(*) from credit_ledger where user_id = ? and reason = 'REPORT_ASK'", Integer.class, userId))
                .isEqualTo(affordable);
    }

    @Test
    void 환불_행은_PG_제약을_통과하고_잔액을_되돌린다() {
        Long userId = newUser();
        int start = credits.balance(userId);
        TransactionTemplate tx = new TransactionTemplate(txManager);

        Long chargeId = tx.execute(s -> credits.chargeReportAsk(userId));
        int after = tx.execute(s -> credits.refundReportAsk(userId, chargeId));

        assertThat(after).isEqualTo(start);
        assertThat(credits.balance(userId)).isEqualTo(start);
        assertThat(jdbc.queryForObject("select refund_of_ledger_id from credit_ledger where user_id = ? and reason = 'REPORT_ASK_REFUND'", Long.class, userId))
                .isEqualTo(chargeId);
    }

    @Test
    void 서로_다른_질문_두_개의_환불은_각각_된다() {
        Long userId = newUser();
        int start = credits.balance(userId);
        TransactionTemplate tx = new TransactionTemplate(txManager);
        Long first = tx.execute(s -> credits.chargeReportAsk(userId));
        Long second = tx.execute(s -> credits.chargeReportAsk(userId));
        assertThat(credits.balance(userId)).isEqualTo(start - 2 * credits.reportAskCost());

        tx.execute(s -> credits.refundReportAsk(userId, first));
        tx.execute(s -> credits.refundReportAsk(userId, second));

        assertThat(credits.balance(userId)).isEqualTo(start);
        assertThat(jdbc.queryForObject("select count(*) from credit_ledger where user_id = ? and reason = 'REPORT_ASK_REFUND'", Integer.class, userId))
                .isEqualTo(2);
    }

    @Test
    void 같은_차감을_유일_인덱스가_두_번_받지_않는다() {
        Long userId = newUser();
        TransactionTemplate tx = new TransactionTemplate(txManager);
        Long chargeId = tx.execute(s -> credits.chargeReportAsk(userId));
        tx.execute(s -> credits.refundReportAsk(userId, chargeId));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                "insert into credit_ledger (user_id, amount, balance_after, reason, refund_of_ledger_id, created_at) values (?, 20, 0, 'REPORT_ASK_REFUND', ?, now())",
                userId, chargeId)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }

    @Test
    void 차감_한_번에_환불은_한_번만_되고_동시에_겹쳐도_더_돌려주지_않는다() throws Exception {
        Long userId = newUser();
        int start = credits.balance(userId);
        TransactionTemplate tx = new TransactionTemplate(txManager);
        Long chargeId = tx.execute(s -> credits.chargeReportAsk(userId));

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                results.add(pool.submit(() -> {
                    go.await();
                    return tx.execute(s -> credits.refundReportAsk(userId, chargeId));
                }));
            }
            go.countDown();
            for (Future<Integer> f : results) f.get();
        } finally {
            pool.shutdownNow();
        }

        assertThat(credits.balance(userId)).isEqualTo(start);
        assertThat(jdbc.queryForObject("select count(*) from credit_ledger where user_id = ? and reason = 'REPORT_ASK_REFUND'", Integer.class, userId))
                .isEqualTo(1);
    }
}
