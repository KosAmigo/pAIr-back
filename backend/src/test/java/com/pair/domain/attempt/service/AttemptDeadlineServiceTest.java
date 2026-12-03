package com.pair.domain.attempt.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.global.error.CodedException;

class AttemptDeadlineServiceTest {

    static final Instant ENDS = Instant.parse("2026-01-01T10:00:00Z");

    final AttemptRepository records = mock(AttemptRepository.class);
    final ExamParticipantRepository participants = mock(ExamParticipantRepository.class);

    AttemptDeadlineService at(Instant now) {
        return new AttemptDeadlineService(records, participants, Clock.fixed(now, ZoneOffset.UTC));
    }

    Attempt live() {
        Attempt a = Attempt.live(7L, 1L, "model", ENDS.minusSeconds(600));
        ReflectionTestUtils.setField(a, "id", 5L);
        when(records.findById(5L)).thenReturn(Optional.of(a));
        when(participants.findSessionEndsAt(7L)).thenReturn(Optional.of(ENDS));
        return a;
    }

    @Test
    void 마감_전에는_통과한다() {
        live();
        assertThatCode(() -> at(ENDS.minusSeconds(1)).requireOpen("5")).doesNotThrowAnyException();
    }

    @Test
    void 마감_뒤라도_유예_안이면_통과한다() {
        live();
        assertThatCode(() -> at(ENDS.plus(AttemptDeadlineService.GRACE)).requireOpen("5")).doesNotThrowAnyException();
    }

    @Test
    void 유예가_지나면_코드가_붙은_409로_거절한다() {
        live();
        assertThatThrownBy(() -> at(ENDS.plus(AttemptDeadlineService.GRACE).plusMillis(1)).requireOpen("5"))
                .isInstanceOfSatisfying(CodedException.class, e -> {
                    assertThat(e.code()).isEqualTo("EXAM_TIME_OVER");
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                });
    }

    @Test
    void 자가진단은_마감이_없다() {
        Attempt a = Attempt.self(1L, 1L, "model", ENDS.minusSeconds(600));
        ReflectionTestUtils.setField(a, "id", 6L);
        when(records.findById(6L)).thenReturn(Optional.of(a));
        assertThatCode(() -> at(ENDS.plusSeconds(3600)).requireOpen("6")).doesNotThrowAnyException();
    }
}
