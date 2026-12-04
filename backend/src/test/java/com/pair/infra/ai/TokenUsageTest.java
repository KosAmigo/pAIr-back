package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TokenUsageTest {

    @Test
    @DisplayName("더하기는 네 값을 각각 더하고, ZERO 는 항등원이다")
    void plus() {
        TokenUsage a = new TokenUsage(100, 20, 30, 40);
        TokenUsage b = new TokenUsage(1, 2, 3, 4);
        assertThat(a.plus(b)).isEqualTo(new TokenUsage(101, 22, 33, 44));
        assertThat(a.plus(TokenUsage.ZERO)).isEqualTo(a);
        assertThat(TokenUsage.ZERO.isZero()).isTrue();
        assertThat(TokenUsage.of(5, 6)).isEqualTo(new TokenUsage(5, 6, 0, 0));
    }
}
