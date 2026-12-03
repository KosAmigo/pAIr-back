package com.pair.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.zaxxer.hikari.HikariDataSource;

import jakarta.persistence.EntityManager;

/** DB 연결 수와 JPA 쿼리 시간 제한이 실제로 적용되는지(설정 이름이 틀리면 조용히 무시되므로) */
class DatabaseLimitsTest extends ExamIntegrationTest {

    @Autowired DataSource dataSource;
    @Autowired EntityManager em;

    @Test
    void poolSizeDefaultsToTen() throws Exception {
        assertThat(dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize()).isEqualTo(10);
    }

    @Test
    void jpaQueriesGetThirtySecondTimeout() {
        var query = em.createQuery("select count(a) from AuthAccount a").unwrap(org.hibernate.query.Query.class);
        assertThat(query.getTimeout()).isEqualTo(30);
    }
}
