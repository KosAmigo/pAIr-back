package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.exam.entity.ExamSession;
import com.pair.global.config.VisionProperties;
import com.pair.global.error.CodedException;

/** 서버 추론 회차의 입장 검사: 요구함(회차 플래그+감독)과 준비됨(스위치+readyz)을 따로 판단하고, 준비 안 됨이면 거절한다 */
class VisionSessionReadyTest {

    final VisionHealthService health = mock(VisionHealthService.class);

    VisionSessionService service(boolean enabled) {
        VisionProperties props = new VisionProperties(enabled, "", "", "", "", 0, 3, 0, 0, 0, 0, 0, 0, true, 0, 0, 0, 0);
        return new VisionSessionService(null, null, null, props, health, Clock.systemUTC());
    }

    ExamSession session(boolean proctoring, boolean serverVision) {
        Instant start = Instant.parse("2026-12-01T00:00:00Z");
        ExamSession s = new ExamSession(1L, "회차", start, start.plusSeconds(3600), proctoring, java.util.List.of(1L), 1L, start);
        s.changeServerVision(serverVision);
        return s;
    }

    @Test
    @DisplayName("백엔드 스위치가 꺼져 있으면 서버 추론 회차도 준비 안 됨이라 거절한다 (PC 분석으로 넘어가지 않는다)")
    void switchOffIsNotReady() {
        when(health.isUp()).thenReturn(true);
        VisionSessionService svc = service(false);
        ExamSession s = session(true, true);

        assertThat(svc.isRequired(s)).isTrue();
        assertThat(svc.isServerReady()).isFalse();
        assertThatThrownBy(() -> svc.requireReadyToEnter(s)).isInstanceOfSatisfying(CodedException.class,
                e -> assertThat(e.code()).isEqualTo("VISION_SERVER_NOT_READY"));
    }

    @Test
    @DisplayName("추론 서버 상태가 내려가 있으면 거절하고, 올라와 있으면 통과한다")
    void healthDecides() {
        VisionSessionService svc = service(true);
        ExamSession s = session(true, true);

        when(health.isUp()).thenReturn(false);
        assertThatThrownBy(() -> svc.requireReadyToEnter(s)).isInstanceOf(CodedException.class);
        when(health.isUp()).thenReturn(true);
        assertThatCode(() -> svc.requireReadyToEnter(s)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("서버 추론을 요구하지 않는 회차(감독 없음·회차 플래그 꺼짐)는 서버 상태와 무관하게 통과한다")
    void notRequiredAlwaysPasses() {
        when(health.isUp()).thenReturn(false);
        VisionSessionService svc = service(false);

        assertThat(svc.isRequired(session(true, false))).isFalse();
        assertThat(svc.isRequired(session(false, true))).isFalse();
        assertThatCode(() -> svc.requireReadyToEnter(session(true, false))).doesNotThrowAnyException();
        assertThatCode(() -> svc.requireReadyToEnter(session(false, true))).doesNotThrowAnyException();
    }
}
