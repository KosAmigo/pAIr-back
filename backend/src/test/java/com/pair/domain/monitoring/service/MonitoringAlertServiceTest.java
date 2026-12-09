package com.pair.domain.monitoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.monitoring.dto.MonitoringResponse.Health;
import com.pair.domain.monitoring.dto.MonitoringResponse.Health.Level;
import com.pair.domain.notification.service.NotificationService;

/** 관리자 알림: 두 번 연속 나쁠 때만, 같은 항목·단계는 한 시간에 한 번, 관리자에게만 */
class MonitoringAlertServiceTest {

    MonitoringService monitoring = mock(MonitoringService.class);
    AuthAccountRepository accounts = mock(AuthAccountRepository.class);
    NotificationService notifications = mock(NotificationService.class);
    Clock clock = Clock.fixed(Instant.parse("2026-12-09T03:10:00Z"), ZoneId.of("UTC"));
    MonitoringAlertService service;

    @BeforeEach
    void setUp() {
        service = new MonitoringAlertService(monitoring, accounts, notifications, clock);
        when(accounts.findActiveAdminIds()).thenReturn(List.of(1L, 2L));
        when(notifications.createForUsers(anyCollection(), anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn(2);
    }

    Health warn(String label) {
        return new Health(label, Level.WARN, "상세");
    }

    Health ok(String label) {
        return new Health(label, Level.OK, "정상");
    }

    @Test
    @DisplayName("처음 한 번 나쁜 값은 알리지 않고, 두 번째 연속에서 알린다")
    void needsTwoInARow() {
        assertThat(service.notifyBad(List.of(warn("CPU")))).isZero();
        verify(notifications, never()).createForUsers(any(), any(), any(), any(), any(), any());

        assertThat(service.notifyBad(List.of(warn("CPU")))).isEqualTo(2);
        verify(notifications).createForUsers(eq(List.of(1L, 2L)), eq("SERVER_ALERT"), eq("서버 주의: CPU"), eq("상세"), eq("/console/monitoring"), anyString());
    }

    @Test
    @DisplayName("중간에 정상으로 돌아오면 횟수가 처음부터 다시 센다")
    void recoveryResetsStreak() {
        service.notifyBad(List.of(warn("CPU")));
        service.notifyBad(List.of(ok("CPU")));
        assertThat(service.notifyBad(List.of(warn("CPU")))).isZero();
    }

    @Test
    @DisplayName("ALERT 는 '확인 필요' 제목, 같은 시간대는 같은 중복 방지 키")
    void alertTitleAndKey() {
        var down = new Health("채점 큐", Level.ALERT, "연결 끊김");
        service.notifyBad(List.of(down));
        service.notifyBad(List.of(down));
        service.notifyBad(List.of(down));

        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(notifications, org.mockito.Mockito.times(2)).createForUsers(any(), any(), title.capture(), any(), any(), key.capture());
        assertThat(title.getAllValues()).containsOnly("서버 확인 필요: 채점 큐");
        assertThat(key.getAllValues()).containsOnly("server-alert:채점 큐:ALERT:2026120912");
    }

    @Test
    @DisplayName("정상인 항목은 알리지 않는다")
    void okIsSilent() {
        service.notifyBad(List.of(ok("CPU")));
        service.notifyBad(List.of(ok("CPU")));
        verify(notifications, never()).createForUsers(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("스케줄러는 지표 읽기가 실패해도 예외를 밖으로 던지지 않는다")
    void schedulerSwallows() {
        when(monitoring.snapshot()).thenThrow(new IllegalStateException("boom"));
        service.checkOnScheduler();
    }
}
