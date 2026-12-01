package com.pair.global.config;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;

/**
 * 주기 작업 잠금(ShedLock). {@code @SchedulerLock} 을 붙인 작업은 같은 이름으로 한 번에 한 서버만 돈다(shedlock 표, V45).
 * 잠금 이름 앞에 env(pair.env-name)를 붙인다: 로컬 서버도 운영 RDS 를 같이 쓰므로, 이름을 같이 쓰면 로컬 서버가 운영의 차례를
 * 가져가(예: 안내 메일) 운영이 건너뛸 수 있다. env 가 같은 서버끼리(블루그린 두 대)만 서로 막는다.
 * 시각은 DB 시각을 써서 서버끼리 시계가 어긋나도 잠금 시간이 맞다.
 * 서버마다 돌아야 하는 작업(과제 생성 워커·생존 신호, 감독 연결 정리, 배치 창구, 채점 생존 신호)에는 붙이지 않는다.
 */
@Configuration
@EnableSchedulerLock(defaultLockAtMostFor = "PT10M")
public class ShedLockConfig {

    @Bean
    public LockProvider lockProvider(DataSource dataSource, @Value("${pair.env-name:local}") String env) {
        LockProvider jdbc = new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
                .withJdbcTemplate(new JdbcTemplate(dataSource))
                .usingDbTime()
                .build());
        // 만든 시각은 따로 꺼낼 수 없어 "최대 잠금 끝 - 최대 잠금 시간"으로 되돌린다
        return config -> jdbc.lock(new LockConfiguration(config.getLockAtMostUntil().minus(config.getLockAtMostFor()),
                lockName(env, config.getName()), config.getLockAtMostFor(), config.getLockAtLeastFor()));
    }

    /** shedlock.name 에 들어가는 이름: env:작업 이름 (100자까지) */
    static String lockName(String env, String name) {
        String full = env + ":" + name;
        return full.length() > 100 ? full.substring(0, 100) : full;
    }
}
