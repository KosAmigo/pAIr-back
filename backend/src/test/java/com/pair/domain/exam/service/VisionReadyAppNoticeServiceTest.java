package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.notification.service.NotificationService;

/** 서버 준비 앱 알림: 받는 사람(회사 매니저·감독관 + 생성자, 중복 제거), 내용, 자동/수동 dedupe, 실패 격리 */
class VisionReadyAppNoticeServiceTest {
    static final Instant STARTS = Instant.parse("2026-12-10T01:00:00Z");

    ExamSessionRepository sessions = mock(ExamSessionRepository.class);
    AuthAccountRepository accounts = mock(AuthAccountRepository.class);
    NotificationService notifications = mock(NotificationService.class);
    VisionReadyAppNoticeService service = new VisionReadyAppNoticeService(sessions, accounts, notifications);

    @BeforeEach
    void seed() {
        ExamSession s = new ExamSession(7L, "백엔드 실전", STARTS, STARTS.plusSeconds(3600), true, List.of(1L), 4L, STARTS);
        ReflectionTestUtils.setField(s, "id", 10L);
        when(sessions.findById(10L)).thenReturn(Optional.of(s));
        when(accounts.findActiveSupervisorIds(7L)).thenReturn(List.of(5L, 6L));
        AuthAccount creator = mock(AuthAccount.class);
        when(creator.isActive()).thenReturn(true);
        when(accounts.findById(4L)).thenReturn(Optional.of(creator));
        when(notifications.createForUsers(anyCollection(), anyString(), anyString(), anyString(), anyString(), any())).thenReturn(3);
    }

    @SuppressWarnings("unchecked")
    private Collection<Long> sentTo() {
        ArgumentCaptor<Collection<Long>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(notifications).createForUsers(ids.capture(), anyString(), anyString(), anyString(), anyString(), any());
        return ids.getValue();
    }

    @Test
    @DisplayName("회사 매니저·감독관 전원과 생성자에게, 제목·본문·회차 링크·회차별 dedupe 키로 만든다")
    void recipientsAndContent() {
        assertThat(service.notifySession(10L, true)).isEqualTo(3);
        verify(notifications).createForUsers(anyCollection(), eq("VISION_SERVER_READY"), eq("AI 감독 서버 준비 완료"),
                eq("'백엔드 실전' 회차의 AI 카메라 감독 서버가 준비되었습니다. 응시자는 시작 30분 전부터 입장할 수 있습니다."),
                eq("/console/sessions/10"), eq("vision-ready:10"));
        assertThat(sentTo()).containsExactlyInAnyOrder(4L, 5L, 6L);
    }

    @Test
    @DisplayName("생성자가 이미 회사 목록에 있어도 한 번만 받는다")
    void noDuplicate() {
        when(accounts.findActiveSupervisorIds(7L)).thenReturn(List.of(4L, 5L));
        service.notifySession(10L, true);
        assertThat(sentTo()).containsExactlyInAnyOrder(4L, 5L);
    }

    @Test
    @DisplayName("다시 알리기(수동)는 dedupe 키 없이 새 알림을 만든다")
    void manualHasNoDedupeKey() {
        service.notifySession(10L, false);
        verify(notifications).createForUsers(anyCollection(), anyString(), anyString(), anyString(), anyString(), isNull());
    }

    @Test
    @DisplayName("탈퇴한 생성자는 받지 않는다")
    void withdrawnCreatorSkipped() {
        AuthAccount gone = mock(AuthAccount.class);
        when(gone.isActive()).thenReturn(false);
        when(accounts.findById(4L)).thenReturn(Optional.of(gone));
        service.notifySession(10L, true);
        assertThat(sentTo()).containsExactlyInAnyOrder(5L, 6L);
    }

    @Test
    @DisplayName("회차가 없으면 0, 알림 저장이 실패해도 예외를 던지지 않는다")
    void neverThrows() {
        assertThat(service.notifySession(99L, true)).isZero();
        when(notifications.createForUsers(anyCollection(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenThrow(new IllegalStateException("db down"));
        assertThat(service.notifySession(10L, true)).isZero();
    }
}
