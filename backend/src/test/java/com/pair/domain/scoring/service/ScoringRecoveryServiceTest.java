package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.scoring.entity.Scoring;
import com.pair.domain.scoring.repository.ScoringBatchRepository;
import com.pair.domain.scoring.repository.ScoringRepository;
import com.pair.domain.scoring.repository.ScoringResultRepository;

/** 끊긴 채점 복구: 생존 신호가 끊긴 채점은 바로, 맡은 곳 없는 SCORING 응시는 5분 뒤에 다시 맡긴다. 살아 있는 채점은 건드리지 않는다 */
class ScoringRecoveryServiceTest {

    static final Instant NOW = Instant.parse("2026-12-01T09:00:00Z");
    static final AttemptStateDto.Status SCORING = AttemptStateDto.Status.SCORING;

    AttemptRepository attempts = mock(AttemptRepository.class);
    ScoringRepository scorings = mock(ScoringRepository.class);
    ScoringBatchRepository batches = mock(ScoringBatchRepository.class);
    ScoringService scoring = mock(ScoringService.class);

    ScoringRecoveryService service(boolean enabled) {
        return new ScoringRecoveryService(attempts, scorings, batches, scoring, Clock.fixed(NOW, ZoneOffset.UTC), 10, enabled);
    }

    static Scoring running(long id, long attemptId, Instant beat) {
        Scoring s = new Scoring(attemptId, 1L, beat, "prod:old");
        ReflectionTestUtils.setField(s, "id", id);
        return s;
    }

    @BeforeEach
    void defaults() {
        when(scorings.findStaleRunning(any())).thenReturn(List.of());
        when(attempts.findIdsByStatus(SCORING)).thenReturn(List.of());
    }

    @Test
    @DisplayName("생존 신호가 끊긴 채점은 닫고 그 응시를 바로 맡긴다(방금 시작한 채점이어도)")
    void resumesInterruptedScoring() {
        when(scorings.findStaleRunning(NOW.minus(ScoringService.STALE_AFTER))).thenReturn(List.of(running(7L, 52L, NOW.minusSeconds(200))));
        when(scorings.closeStale(eq(7L), any(), eq(ScoringResultRepository.STALE), eq(NOW))).thenReturn(1);
        when(attempts.findIdsByStatus(SCORING)).thenReturn(List.of(52L));
        when(scorings.findAttemptIdsStartedSince(List.of(52L), NOW.minus(ScoringRecoveryService.ORPHAN_AFTER))).thenReturn(List.of(52L));

        assertThat(service(true).recover()).isEqualTo(1);

        verify(scoring).scoreAsync("52");
    }

    @Test
    @DisplayName("다른 서버가 먼저 닫은 끊긴 채점은 여기서 다시 맡기지 않는다")
    void skipsWhenAnotherServerClosedIt() {
        when(scorings.findStaleRunning(any())).thenReturn(List.of(running(7L, 52L, NOW.minusSeconds(200))));
        when(scorings.closeStale(eq(7L), any(), any(), any())).thenReturn(0);
        when(attempts.findIdsByStatus(SCORING)).thenReturn(List.of(52L));
        when(scorings.findAttemptIdsStartedSince(any(), any())).thenReturn(List.of(52L));

        assertThat(service(true).recover()).isZero();

        verify(scoring, never()).scoreAsync(anyString());
    }

    @Test
    @DisplayName("살아 있는 채점(RUNNING)이 있는 응시는 맡기지 않는다")
    void leavesLiveScoringAlone() {
        when(attempts.findIdsByStatus(SCORING)).thenReturn(List.of(52L));
        when(scorings.findByAttemptIdInAndStatus(List.of(52L), "RUNNING")).thenReturn(List.of(running(7L, 52L, NOW)));
        when(attempts.findIdsByStatusSettledBefore(eq(SCORING), any())).thenReturn(List.of(52L));

        assertThat(service(true).recover()).isZero();

        verify(scoring, never()).scoreAsync(anyString());
    }

    @Test
    @DisplayName("맡은 곳 없는 SCORING 응시는 5분이 지나고 그동안 채점을 시작하지 않았을 때만 맡긴다")
    void resumesOrphansAfterWaiting() {
        // 53: 5분 넘게 기다림·채점 시작 없음 → 맡김, 54: 아직 5분 안 됨, 55: 5분 안에 채점을 시작한 적 있음(다른 서버가 하다가 끝냄 등)
        when(attempts.findIdsByStatus(SCORING)).thenReturn(List.of(53L, 54L, 55L));
        when(attempts.findIdsByStatusSettledBefore(SCORING, NOW.minus(ScoringRecoveryService.ORPHAN_AFTER))).thenReturn(List.of(53L, 55L));
        when(scorings.findAttemptIdsStartedSince(List.of(53L, 54L, 55L), NOW.minus(ScoringRecoveryService.ORPHAN_AFTER))).thenReturn(List.of(55L));

        assertThat(service(true).recover()).isEqualTo(1);

        verify(scoring).scoreAsync("53");
        verify(scoring, never()).scoreAsync("54");
        verify(scoring, never()).scoreAsync("55");
    }

    @Test
    @DisplayName("실전 시험 배치 채점 중인 응시는 오래 기다려도 맡기지 않는다(배치 서비스가 이어 간다)")
    void leavesBatchScoringAlone() {
        when(attempts.findIdsByStatus(SCORING)).thenReturn(List.of(60L));
        when(attempts.findIdsByStatusSettledBefore(eq(SCORING), any())).thenReturn(List.of(60L));
        when(batches.findOpenAttemptIds(List.of(60L))).thenReturn(List.of(60L));

        assertThat(service(true).recover()).isZero();

        verify(scoring, never()).scoreAsync(anyString());
    }

    @Test
    @DisplayName("24시간 채점 한도를 넘은 응시는 다시 맡기지 않고 ERROR 로 둔다")
    void marksFailedWhenOverLimit() {
        when(attempts.findIdsByStatus(SCORING)).thenReturn(List.of(52L));
        when(attempts.findIdsByStatusSettledBefore(eq(SCORING), any())).thenReturn(List.of(52L));
        when(scorings.countByAttemptIdAndStartedAtAfter(eq(52L), any())).thenReturn(10L);

        assertThat(service(true).recover()).isZero();

        verify(scoring, never()).scoreAsync(anyString());
        verify(scoring).markFailed(eq("52"), any());
    }

    @Test
    @DisplayName("SCORING 응시가 없으면 맡길 것이 없다")
    void noopWhenNothingWaiting() {
        assertThat(service(true).recover()).isZero();

        verify(scorings, never()).countByAttemptIdAndStartedAtAfter(anyLong(), any());
        verifyNoInteractions(scoring);
    }

    @Test
    @DisplayName("꺼져 있으면 주기 작업이 아무것도 하지 않고, 오류가 나도 밖으로 던지지 않는다")
    void disabledAndSwallowsErrors() {
        service(false).scheduled();
        verifyNoInteractions(attempts, scorings, batches, scoring);

        when(scorings.findStaleRunning(any())).thenThrow(new IllegalStateException("db down"));
        service(true).scheduled(); // 예외가 밖으로 나오지 않아야 한다
    }
}
