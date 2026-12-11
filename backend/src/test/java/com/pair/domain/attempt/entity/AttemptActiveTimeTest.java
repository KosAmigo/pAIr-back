package com.pair.domain.attempt.entity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 자가진단 풀이 시간: 화면 신호 사이가 짧으면 더하고, 오래 비었으면(자리 비움) 더하지 않는다 */
class AttemptActiveTimeTest {

    private static final Duration MAX_GAP = Duration.ofSeconds(90);

    @Test
    void syncNeverMovesStatusBackward() {
        Instant t = Instant.parse("2026-11-30T03:00:00Z");
        Attempt a = Attempt.self(1L, 1L, "m", t);
        a.sync(com.pair.domain.attempt.dto.AttemptStateDto.Status.FOLLOWUP, t, null);
        a.sync(com.pair.domain.attempt.dto.AttemptStateDto.Status.SCORING, null, t);
        a.sync(com.pair.domain.attempt.dto.AttemptStateDto.Status.SOLVING, null, null);
        a.sync(com.pair.domain.attempt.dto.AttemptStateDto.Status.FOLLOWUP, t, null);
        assertThat(a.getStatus()).isEqualTo(com.pair.domain.attempt.dto.AttemptStateDto.Status.SCORING);
    }

    @Test
    void countsOnlyTimeBetweenCloseSignals() {
        Instant t0 = Instant.parse("2026-11-30T03:00:00Z");
        Attempt a = Attempt.self(1L, 1L, "m", t0.minus(Duration.ofDays(3)));   // 사흘 전에 시작
        assertThat(a.activeElapsed(t0, MAX_GAP)).isZero();

        a.touchActive(t0, MAX_GAP);                                // 처음 연 순간부터 센다
        a.touchActive(t0.plusSeconds(30), MAX_GAP);
        a.touchActive(t0.plusSeconds(60), MAX_GAP);
        assertThat(a.activeElapsed(t0.plusSeconds(60), MAX_GAP)).isEqualTo(60);
        // 마지막 신호 뒤 아직 끊긴 게 아니면 그 시간도 보인다
        assertThat(a.activeElapsed(t0.plusSeconds(80), MAX_GAP)).isEqualTo(80);

        // 한 시간 자리를 비웠다 돌아오면 그 한 시간은 빠진다
        Instant back = t0.plusSeconds(60 + 3600);
        assertThat(a.activeElapsed(back, MAX_GAP)).isEqualTo(60);
        a.touchActive(back, MAX_GAP);
        a.touchActive(back.plusSeconds(30), MAX_GAP);
        assertThat(a.activeElapsed(back.plusSeconds(30), MAX_GAP)).isEqualTo(90);
    }
}
