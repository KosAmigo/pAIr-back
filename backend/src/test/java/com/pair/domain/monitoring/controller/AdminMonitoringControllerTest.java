package com.pair.domain.monitoring.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.monitoring.dto.MonitoringResponse;
import com.pair.domain.monitoring.dto.MonitoringResponse.Range;
import com.pair.global.error.BadRequestException;
import com.pair.domain.monitoring.service.MonitoringService;
import com.pair.global.error.ForbiddenException;
import com.pair.global.security.CurrentUser;
import com.pair.global.security.CurrentUser.Role;

/** 서버 현황은 관리자만: 비관리자는 서비스에 닿기 전에 거절 */
class AdminMonitoringControllerTest {

    MonitoringService service = mock(MonitoringService.class);
    AdminMonitoringController controller = new AdminMonitoringController(service);

    @Test
    @DisplayName("관리자는 서비스의 현황을 그대로 받는다")
    void admin() {
        var response = new MonitoringResponse(Instant.EPOCH, 1, null, null, null, null, List.of(), List.of());
        when(service.snapshot(Range.M10)).thenReturn(response);
        when(service.snapshot(Range.H24)).thenReturn(response);
        assertThat(controller.snapshot(new CurrentUser(1L, Role.ADMIN, null), null)).isSameAs(response);
        assertThat(controller.snapshot(new CurrentUser(1L, Role.ADMIN, null), "24h")).isSameAs(response);
    }

    @Test
    @DisplayName("알 수 없는 구간은 400")
    void badRange() {
        assertThatThrownBy(() -> controller.snapshot(new CurrentUser(1L, Role.ADMIN, null), "7d")).isInstanceOf(BadRequestException.class);
    }

    @Test
    @DisplayName("매니저·감독관은 403")
    void nonAdmin() {
        assertThatThrownBy(() -> controller.snapshot(new CurrentUser(2L, Role.MANAGER, 10L), null)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> controller.snapshot(new CurrentUser(3L, Role.PROCTOR, 10L), null)).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(service);
    }
}
