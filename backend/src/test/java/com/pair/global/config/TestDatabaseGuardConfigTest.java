package com.pair.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.beans.factory.annotation.Autowired;

class TestDatabaseGuardConfigTest extends ExamIntegrationTest {

    @Autowired Environment env;

    @Test
    void 운영_RDS_주소는_막고_로컬_주소는_통과시킨다() {
        String rds = "jdbc:postgresql://pair-db.c9806yki8nbh.ap-northeast-2.rds.amazonaws.com:5432/pair";
        assertThatThrownBy(() -> TestDatabaseGuardConfig.check(rds, false)).isInstanceOf(IllegalStateException.class).hasMessageContaining("pair-db");
        assertThatThrownBy(() -> TestDatabaseGuardConfig.check("jdbc:postgresql://10.0.0.5:5432/pair", false)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> TestDatabaseGuardConfig.check("jdbc:postgresql://localhost.evil.com:5432/pair", false)).isInstanceOf(IllegalStateException.class);
        assertThatCode(() -> TestDatabaseGuardConfig.check("jdbc:h2:mem:exam", false)).doesNotThrowAnyException();
        assertThatCode(() -> TestDatabaseGuardConfig.check("jdbc:postgresql://localhost:55432/pair", false)).doesNotThrowAnyException();
        assertThatCode(() -> TestDatabaseGuardConfig.check("jdbc:postgresql://127.0.0.1:5432/pair", false)).doesNotThrowAnyException();
        assertThatCode(() -> TestDatabaseGuardConfig.check(null, false)).doesNotThrowAnyException();
        assertThatCode(() -> TestDatabaseGuardConfig.check(rds, true)).doesNotThrowAnyException();
    }

    @Test
    void 통합_테스트는_H2_에_붙어_있다() {
        assertThat(env.getProperty("spring.datasource.url")).startsWith("jdbc:h2:");
    }
}
