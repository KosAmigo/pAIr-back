package com.pair.domain.taskgen.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.TaskGenAutoRequest;
import com.pair.domain.taskgen.dto.TaskGenPreviewRequest;
import com.pair.domain.taskgen.dto.TaskGenRequest;
import com.pair.domain.taskgen.dto.TaskGenStartRequest;
import com.pair.domain.taskgen.dto.VariantBackfillRequest;
import com.pair.domain.taskgen.repository.GeneratedTaskRepository;
import com.pair.domain.taskgen.repository.TaskGenCallRepository;
import com.pair.domain.taskgen.repository.TaskGenJobRepository;
import com.pair.domain.taskgen.service.BizTaskGeneratorService;
import com.pair.domain.taskgen.service.DevTaskGeneratorService;
import com.pair.domain.taskgen.service.TaskAutoService;
import com.pair.domain.taskgen.service.TaskGenContentService;
import com.pair.domain.taskgen.service.TaskGenCostService;
import com.pair.domain.taskgen.service.TaskGenJobService;
import com.pair.domain.taskgen.service.TaskSuggestionService;
import com.pair.domain.taskgen.service.VariantBackfillService;
import com.pair.global.config.TaskGenProperties;
import com.pair.global.error.ConflictException;
import com.pair.global.security.CurrentUser;
import com.pair.infra.storage.TaskFileStorageGuard;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** pair.taskgen.enabled=false 일 때: 생성 API 는 409, 설정 조회는 enabled=false, 워커는 작업을 줍지 않는다. 켜면(기본) 지금과 같다 */
class TaskGenDisabledTest {

    private static final CurrentUser ADMIN = new CurrentUser(1L, CurrentUser.Role.ADMIN, null);

    private static TaskGenProperties props(Boolean enabled) {
        return new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, enabled);
    }

    private final TaskGenJobService jobs = mock(TaskGenJobService.class);
    private final TaskAutoService auto = mock(TaskAutoService.class);
    private final VariantBackfillService backfill = mock(VariantBackfillService.class);

    private TaskGenController controller(Boolean enabled) {
        return new TaskGenController(jobs, mock(GeneratedTaskRepository.class), mock(TaskSuggestionService.class), auto, mock(TaskGenContentService.class),
                mock(TaskGenCostService.class), backfill, props(enabled),
                mock(com.pair.domain.taskgen.service.TaskGenCapacityService.class));
    }

    @Test
    @DisplayName("꺼지면 시작, 자동 생성, 주제 미리보기, 언어판 붙이기가 409(쉬운 문구)이고 서비스는 건드리지 않는다")
    void disabledRejectsGeneration() {
        TaskGenController c = controller(false);
        assertThatThrownBy(() -> c.start(ADMIN, new TaskGenStartRequest("DEV", "주제", "함정", null, null, null, null, null)))
                .isInstanceOf(ConflictException.class).hasMessage(TaskGenProperties.DISABLED_MESSAGE);
        assertThatThrownBy(() -> c.preview(ADMIN, new TaskGenPreviewRequest(null, null, null, null, null))).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> c.startAuto(ADMIN, new TaskGenAutoRequest("DEV", 60, null, 1, null, null, null, null))).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> c.startVariants(ADMIN, new VariantBackfillRequest(List.of("a")))).isInstanceOf(ConflictException.class);
        verifyNoInteractions(auto, backfill);
        verify(jobs, org.mockito.Mockito.never()).start(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("설정 조회: 끄면 enabled=false, 켜거나 값이 없으면 true")
    void configReportsFlag() {
        assertThat(controller(false).config(ADMIN).enabled()).isFalse();
        assertThat(controller(true).config(ADMIN).enabled()).isTrue();
        assertThat(controller(null).config(ADMIN).enabled()).isTrue();
    }

    @Test
    @DisplayName("켜져 있으면 언어판 붙이기가 그대로 서비스로 간다")
    void enabledPassesThrough() {
        controller(true).startVariants(ADMIN, new VariantBackfillRequest(List.of("a")));
        verify(backfill).start(List.of("a"), 1L);
    }

    @Test
    @DisplayName("꺼진 서버의 워커는 대기 작업을 줍지 않는다. 켜져 있으면 집으려고 조회한다")
    void workerSkipsWhenDisabled() {
        TaskGenJobRepository repo = mock(TaskGenJobRepository.class);
        TaskGenJobService off = service(repo).withGenerationEnabled(false);
        off.tick();
        verifyNoInteractions(repo);
        assertThatThrownBy(() -> off.start(new TaskGenRequest("DEV", "t", "f", "SELF", 60, List.of("usage")), 1L)).isInstanceOf(ConflictException.class);

        service(repo).tick();
        verify(repo).requeueStale(org.mockito.ArgumentMatchers.eq("env"), org.mockito.ArgumentMatchers.any());
    }

    private static TaskGenJobService service(TaskGenJobRepository repo) {
        return new TaskGenJobService(mock(DevTaskGeneratorService.class), mock(BizTaskGeneratorService.class), new TaskFileStorageGuard("s3", "jdbc:h2:mem:x"),
                repo, mock(TaskGenCallRepository.class), new ObjectMapper(), "env", 2, true);
    }
}
