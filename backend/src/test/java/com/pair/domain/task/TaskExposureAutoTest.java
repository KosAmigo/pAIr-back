package com.pair.domain.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.pair.domain.exam.dto.ExamSessionClosedDto;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.task.service.TaskConsoleService;
import com.pair.domain.task.service.TaskExposureAutoService;
import com.pair.domain.task.service.TaskExposureService;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import com.pair.global.config.ExamProperties;

/** 회차 종료 알림 처리: 꺼짐, 실패 분리, 커밋 뒤에만 받는다 */
class TaskExposureAutoTest {

    private final TaskConsoleService console = mock(TaskConsoleService.class);
    private final TaskExposureService exposures = mock(TaskExposureService.class);
    private final TaskRepository records = mock(TaskRepository.class);
    private final ExamSessionRepository sessions = mock(ExamSessionRepository.class);
    private final GeneratedTaskRepository ids = mock(GeneratedTaskRepository.class);

    private TaskExposureAutoService service(boolean enabled) {
        var props = new ExamProperties(null, null, 0, 0, 0, 0, false,
                new ExamProperties.TaskExposure(3, 5, new ExamProperties.Auto(enabled)));
        return new TaskExposureAutoService(console, exposures, records, sessions, ids,
                Clock.fixed(Instant.parse("2026-12-03T00:00:00Z"), ZoneOffset.UTC), props, mock(PlatformTransactionManager.class));
    }

    @Test
    @DisplayName("auto.enabled=false 면 회차가 닫혀도 아무것도 하지 않는다")
    void disabledDoesNothing() {
        service(false).onSessionClosed(new ExamSessionClosedDto(1));

        verifyNoInteractions(sessions, records, console, exposures);
    }

    @Test
    @DisplayName("은퇴 처리가 실패해도 예외가 밖으로 나가지 않는다(회차 종료에 영향 없음)")
    void failureDoesNotEscape() {
        when(sessions.findById(anyLong())).thenThrow(new IllegalStateException("DB 오류"));

        assertThatCode(() -> service(true).onSessionClosed(new ExamSessionClosedDto(7))).doesNotThrowAnyException();
        verify(sessions).findById(7L);
    }

    @Test
    @DisplayName("회차 종료 트랜잭션이 커밋된 뒤에만 받는다")
    void listensAfterCommit() throws Exception {
        var m = TaskExposureAutoService.class.getMethod("onSessionClosed", ExamSessionClosedDto.class);

        assertThat(m.getAnnotation(TransactionalEventListener.class).phase()).isEqualTo(TransactionPhase.AFTER_COMMIT);
    }
}
