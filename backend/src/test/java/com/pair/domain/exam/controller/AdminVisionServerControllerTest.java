package com.pair.domain.exam.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import com.pair.domain.exam.dto.VisionServerBusyResponse;
import com.pair.domain.exam.dto.VisionServerStatusResponse;
import com.pair.domain.exam.dto.VisionServerStatusResponse.State;
import com.pair.domain.exam.exception.VisionServerBusyException;
import com.pair.domain.exam.service.VisionServerService;
import com.pair.global.error.ForbiddenException;
import com.pair.global.security.CurrentUser;
import com.pair.global.security.CurrentUser.Role;

/** 컨트롤러 단위: 응시자 때문에 끄기가 거절되면 409 + {code, activeParticipants}, force 는 서비스까지 전달, 비관리자는 서비스에 닿지 못함 */
class AdminVisionServerControllerTest {

    VisionServerService service = mock(VisionServerService.class);
    AdminVisionServerController controller = new AdminVisionServerController(service);
    CurrentUser admin = new CurrentUser(1L, Role.ADMIN, null);
    VisionServerStatusResponse off = new VisionServerStatusResponse(State.OFF, null, null, 0, null, null, null, 0, null, null);

    @Test
    @DisplayName("409 본문은 ACTIVE_PARTICIPANTS 코드와 응시자 수")
    void busyBody() {
        var response = controller.busy(new VisionServerBusyException(4));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isEqualTo(new VisionServerBusyResponse("ACTIVE_PARTICIPANTS", 4));
    }

    @Test
    @DisplayName("끄기·켜기는 202, force 값은 그대로 서비스에 전달")
    void acceptedAndForce() {
        when(service.stop(true)).thenReturn(off);
        when(service.start()).thenReturn(off);
        assertThat(controller.stop(admin, true).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(controller.start(admin).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(service).stop(true);
    }

    @Test
    @DisplayName("상태 조회는 서비스의 상태를 그대로 돌려준다")
    void statusPassthrough() {
        when(service.status()).thenReturn(off);
        assertThat(controller.status(admin)).isSameAs(off);
    }

    @Test
    @DisplayName("관리자가 아니면 서비스를 부르지 않고 거절")
    void nonAdmin() {
        CurrentUser manager = new CurrentUser(2L, Role.MANAGER, 10L);
        assertThatThrownBy(() -> controller.stop(manager, true)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> controller.start(manager)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> controller.status(manager)).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(service);
    }
}
