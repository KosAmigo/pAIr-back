package com.pair.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;

import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;

/** 주기 작업 잠금: 같은 이름은 한 번에 하나만 잡히고, 표에는 env 를 붙인 이름으로 남는다 (H2) */
class ShedLockConfigTest extends ExamIntegrationTest {

    @Autowired LockProvider locks;
    @Autowired JdbcTemplate jdbc;
    @Value("${pair.env-name:local}") String env;

    LockConfiguration config(String name) {
        return new LockConfiguration(Instant.now(), name, Duration.ofMinutes(1), Duration.ZERO);
    }

    @Test
    void 같은_이름은_한_번에_하나만_잡히고_풀면_다시_잡힌다() {
        String name = "test-" + UUID.randomUUID().toString().substring(0, 8);

        Optional<SimpleLock> first = locks.lock(config(name));
        assertThat(first).isPresent();
        assertThat(locks.lock(config(name))).isEmpty(); // 다른 서버(같은 env)는 건너뛴다

        assertThat(jdbc.queryForObject("select count(*) from shedlock where name = ?", Integer.class, env + ":" + name)).isEqualTo(1);

        first.get().unlock();
        Optional<SimpleLock> again = locks.lock(config(name));
        assertThat(again).isPresent();
        again.get().unlock();
    }

    @Test
    void 이름은_env_를_붙이고_100자로_자른다() {
        assertThat(ShedLockConfig.lockName("prod", "examSendReminders")).isEqualTo("prod:examSendReminders");
        assertThat(ShedLockConfig.lockName("e".repeat(90), "x".repeat(20))).hasSize(100);
    }
}
