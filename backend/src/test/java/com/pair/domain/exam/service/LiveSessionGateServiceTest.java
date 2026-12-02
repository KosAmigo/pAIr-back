package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.exam.service.LiveSessionGateService.Gate;

/** 배포 금지 확인: 진행 중이거나 곧 시작하는 회차가 있으면 막고, 없으면 연다 */
class LiveSessionGateServiceTest {

    static final Instant NOW = Instant.parse("2026-12-02T01:00:00Z");

    ExamSessionRepository sessions = mock(ExamSessionRepository.class);
    LiveSessionGateService gate = new LiveSessionGateService(sessions, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("회차가 없으면 배포를 막지 않는다")
    void openWhenNothingRuns() {
        Gate g = gate.gate(null);
        assertThat(g).isEqualTo(new Gate(0, 0, 0, false, 10));
    }

    @Test
    @DisplayName("진행 중인 회차가 있으면 막고, 서버 추론 회차 수를 따로 알린다")
    void blockedWhileLive() {
        when(sessions.countInProgress(NOW)).thenReturn(2L);
        when(sessions.countInProgressServerVision(NOW)).thenReturn(1L);

        Gate g = gate.gate(10);

        assertThat(g.blocked()).isTrue();
        assertThat(g.live()).isEqualTo(2);
        assertThat(g.serverVision()).isEqualTo(1);
    }

    @Test
    @DisplayName("within 분 안에 시작하는 회차가 있으면 아직 시작 전이어도 막는다")
    void blockedWhenStartingSoon() {
        when(sessions.countStartingBetween(NOW.plusMillis(1), NOW.plus(Duration.ofMinutes(30)))).thenReturn(1L);

        Gate g = gate.gate(30);

        assertThat(g).isEqualTo(new Gate(0, 0, 1, true, 30));
    }

    @Test
    @DisplayName("within 이 0 이면 곧 시작하는 회차는 보지 않고, 음수·너무 큰 값은 범위 안으로 맞춘다")
    void clampsWithin() {
        assertThat(gate.gate(0).withinMinutes()).isZero();
        verify(sessions, never()).countStartingBetween(any(), any());
        assertThat(gate.gate(-5).withinMinutes()).isZero();
        assertThat(gate.gate(99999).withinMinutes()).isEqualTo(LiveSessionGateService.MAX_WITHIN_MINUTES);
    }
}
