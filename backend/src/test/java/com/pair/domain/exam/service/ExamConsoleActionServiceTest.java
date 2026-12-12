package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.pair.domain.exam.dto.ParticipantResponse;
import com.pair.domain.exam.dto.RestoreAllResponse;
import com.pair.domain.exam.dto.RetentionResponse;
import com.pair.domain.exam.entity.ExamAuditLog.Action;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.global.security.CurrentUser;

/** 링크 복구·보관 연장·다시 넘기기: 변경이 끝난 뒤에만 기록하고, 변경이 던지면 기록하지 않는다 */
class ExamConsoleActionServiceTest {

    private static final CurrentUser MANAGER = new CurrentUser(7L, CurrentUser.Role.MANAGER, 70L);

    ExamSessionService sessions = mock(ExamSessionService.class);
    ConnectionGraceService grace = mock(ConnectionGraceService.class);
    SnapshotRetentionService retention = mock(SnapshotRetentionService.class);
    AutoSubmitService autoSubmit = mock(AutoSubmitService.class);
    ExamSessionRepository sessionRecords = mock(ExamSessionRepository.class);
    ExamAuditService audit = mock(ExamAuditService.class);
    ExamConsoleActionService service;

    @BeforeEach
    void setUp() {
        when(sessionRecords.findCompanyIdById(5L)).thenReturn(Optional.of(70L));
        service = new ExamConsoleActionService(sessions, grace, retention, autoSubmit, sessionRecords, audit);
    }

    @Test
    void 링크_복구는_대상자_번호와_함께_기록한다() {
        when(grace.restore(5L, 9L, 7L)).thenReturn(mock(ParticipantResponse.class));

        service.restoreLink(MANAGER, 5L, 9L);

        verify(audit).record(MANAGER, 70L, 5L, 9L, Action.LINK_RESTORED, Map.of());
    }

    @Test
    void 일괄_복구는_복구_인원을_기록한다() {
        when(grace.restoreAllExpired(5L, 7L)).thenReturn(new RestoreAllResponse(3));

        service.restoreLinks(MANAGER, 5L);

        verify(audit).record(MANAGER, 70L, 5L, null, Action.LINKS_RESTORED_ALL, Map.of("restored", 3));
    }

    @Test
    void 보관_연장은_연장_횟수와_일수를_기록한다() {
        Instant before = Instant.parse("2026-01-10T00:00:00Z");
        Instant after = Instant.parse("2026-01-17T00:00:00Z");
        var entry = new RetentionResponse.Entry(1, 7L, Instant.parse("2026-01-09T00:00:00Z"), 7, before, after);
        var view = mock(RetentionResponse.class);
        when(view.history()).thenReturn(List.of(entry));
        when(retention.extend(5L, 7L)).thenReturn(view);

        service.extendRetention(MANAGER, 5L);

        ArgumentCaptor<Map<String, Object>> summary = ArgumentCaptor.forClass(Map.class);
        verify(audit).record(any(), anyLong(), anyLong(), any(), org.mockito.ArgumentMatchers.eq(Action.RETENTION_EXTENDED), summary.capture());
        assertThat(summary.getValue()).containsEntry("seq", 1).containsEntry("days", 7)
                .containsEntry("expiresBefore", before.toString()).containsEntry("expiresAfter", after.toString());
    }

    @Test
    void 변경이_실패하면_기록하지_않는다() {
        when(grace.restore(5L, 9L, 7L)).thenThrow(new IllegalStateException("만료되지 않은 링크입니다."));

        assertThatThrownBy(() -> service.restoreLink(MANAGER, 5L, 9L)).isInstanceOf(IllegalStateException.class);

        verify(audit, never()).record(any(), anyLong(), anyLong(), any(), any(), any());
    }

    @Test
    void 다시_넘기기는_남은_건수를_기록한다() {
        when(autoSubmit.rescue(5L)).thenReturn(new AutoSubmitService.RescueResult(2, 1));

        service.rescue(MANAGER, 5L);

        verify(audit).recordAlone(MANAGER, 70L, 5L, null, Action.RESCUE_REQUESTED, Map.of("pending", 2, "failed", 1));
    }
}
