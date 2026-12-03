package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

import com.pair.domain.exam.MutableClock;
import com.pair.domain.exam.entity.EnvCheckPhoto;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.entity.SnapshotRetentionExtension;
import com.pair.domain.exam.repository.EnvCheckPhotoRepository;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.exam.repository.SnapshotRetentionExtensionRepository;
import com.pair.global.config.ExamProperties;
import com.pair.global.config.VisionProperties;
import com.pair.infra.storage.SnapshotStorage;

/** 환경 점검 사진도 감독 사진과 같은 회차별 보관 규칙(서버 추론 3일, 아니면 7일, 연장 반영)으로 지운다. */
class EnvCheckPhotoPurgeTest {

    static final Instant ENDS = Instant.parse("2026-11-25T12:00:00Z");
    static final Long SESSION_ID = 9L;

    final MutableClock clock = new MutableClock(ENDS);
    final EnvCheckPhotoRepository photos = mock(EnvCheckPhotoRepository.class);
    final ExamSessionRepository sessions = mock(ExamSessionRepository.class);
    final SnapshotRetentionExtensionRepository extensions = mock(SnapshotRetentionExtensionRepository.class);
    final SnapshotStorage storage = mock(SnapshotStorage.class);
    EnvCheckPhotoService service;
    EnvCheckPhoto photo;

    @BeforeEach
    void setUp() {
        SnapshotRetentionService retention = new SnapshotRetentionService(sessions, extensions,
                ExamProperties.defaults(), VisionProperties.defaults(), clock);
        service = new EnvCheckPhotoService(mock(ExamParticipantRepository.class), photos, mock(SnapshotValidationService.class),
                storage, retention, sessions, extensions, clock);
        photo = new EnvCheckPhoto(1L, EnvCheckPhoto.Stage.WRIST, ENDS);
        photo.attachFile("env/k", 10);
        when(photos.findSessionIdsWithLive(any())).thenReturn(List.of(SESSION_ID));
        when(photos.findLiveOfSession(anyLong(), any(Pageable.class))).thenReturn(List.of(photo)).thenReturn(List.of());
        when(extensions.findBySessionIdOrderBySeqAsc(SESSION_ID)).thenReturn(List.of());
    }

    private void sessionIs(boolean serverVision) {
        ExamSession s = new ExamSession(1L, "t", ENDS.minusSeconds(3600), ENDS, true, List.of(1L), 1L, ENDS.minusSeconds(7200));
        s.changeServerVision(serverVision);
        when(sessions.findById(SESSION_ID)).thenReturn(Optional.of(s));
    }

    @Test
    @DisplayName("서버 추론 회차는 종료 3일 뒤에 지운다 (그 전에는 남긴다)")
    void visionSessionPurgedAfterThreeDays() {
        sessionIs(true);
        clock.set(ENDS.plus(Duration.ofDays(3)).minusSeconds(1));
        assertThat(service.purgeExpired()).isZero();
        verify(storage, never()).delete(any());

        clock.set(ENDS.plus(Duration.ofDays(3)).plusSeconds(1));
        assertThat(service.purgeExpired()).isEqualTo(1);
        verify(storage).delete("env/k");
        assertThat(photo.getDeletedAt()).isNotNull();
    }

    @Test
    @DisplayName("서버 추론이 아닌 회차는 종료 7일 뒤에 지운다 (3일 뒤에는 남긴다)")
    void legacySessionPurgedAfterSevenDays() {
        sessionIs(false);
        clock.set(ENDS.plus(Duration.ofDays(3)).plusSeconds(1));
        assertThat(service.purgeExpired()).isZero();
        verify(storage, never()).delete(any());

        clock.set(ENDS.plus(Duration.ofDays(7)).plusSeconds(1));
        assertThat(service.purgeExpired()).isEqualTo(1);
        verify(storage).delete("env/k");
    }

    @Test
    @DisplayName("보관을 연장하면 삭제가 미뤄진다 (서버 추론 회차는 3일 연장 → 6일 뒤)")
    void extensionDelaysPurge() {
        sessionIs(true);
        SnapshotRetentionExtension ext = mock(SnapshotRetentionExtension.class);
        when(extensions.findBySessionIdOrderBySeqAsc(SESSION_ID)).thenReturn(List.of(ext));

        clock.set(ENDS.plus(Duration.ofDays(3)).plusSeconds(1));
        assertThat(service.purgeExpired()).isZero();
        verify(storage, never()).delete(any());

        clock.set(ENDS.plus(Duration.ofDays(6)).plusSeconds(1));
        assertThat(service.purgeExpired()).isEqualTo(1);
    }
}
