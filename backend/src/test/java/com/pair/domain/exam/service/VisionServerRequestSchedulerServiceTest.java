package com.pair.domain.exam.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.pair.domain.exam.dto.VisionServerStatusResponse;
import com.pair.domain.exam.dto.VisionServerStatusResponse.State;

/** 켜기 요청 점검: 대기 요청이 있고 서버가 준비됨일 때만 처리됨으로 바꾸며, 서버를 켜거나 끄지 않는다 */
class VisionServerRequestSchedulerServiceTest {

    VisionServerRequestService requests = mock(VisionServerRequestService.class);
    VisionServerService server = mock(VisionServerService.class);
    VisionReadyMailService notices = mock(VisionReadyMailService.class);
    VisionServerRequestSchedulerService scheduler = new VisionServerRequestSchedulerService(requests, server, notices);

    private static VisionServerStatusResponse status(State state) {
        return new VisionServerStatusResponse(state, null, null, 0, null, null, null, 0, null, null);
    }

    @Test
    @DisplayName("대기 요청이 없으면 추론 서버 상태를 묻지 않는다")
    void noPendingSkipsServer() {
        when(requests.hasPending()).thenReturn(false);
        scheduler.tickOnce();
        verify(requests).purgeEnded();
        verifyNoInteractions(server);
    }

    @Test
    @DisplayName("서버가 준비됨이면 대기 요청을 모두 처리됨으로")
    void readyMarksHandled() {
        when(requests.hasPending()).thenReturn(true);
        when(server.status()).thenReturn(status(State.READY));
        scheduler.tickOnce();
        verify(requests).markAllHandled();
        verify(notices).sendAllUnnotified();
    }

    @Test
    @DisplayName("대기 요청은 없어도 아직 안 알린 요청이 있으면 서버가 준비됨일 때 알린다 (이전 점검에서 메일이 실패한 경우)")
    void retriesUnnotified() {
        when(requests.hasPending()).thenReturn(false);
        when(notices.hasUnnotified()).thenReturn(true);
        when(server.status()).thenReturn(status(State.READY));
        scheduler.tickOnce();
        verify(notices).sendAllUnnotified();
    }

    @Test
    @DisplayName("서버가 아직 준비되지 않았으면 대기 상태 그대로, 켜기·끄기는 부르지 않는다")
    void notReadyKeepsPending() {
        when(requests.hasPending()).thenReturn(true);
        for (State s : new State[] {State.OFF, State.STARTING, State.STOPPING, State.ERROR}) {
            when(server.status()).thenReturn(status(s));
            scheduler.tickOnce();
        }
        verify(requests, never()).markAllHandled();
        verify(notices, never()).sendAllUnnotified();
        verify(server, never()).start();
        verify(server, never()).stop(org.mockito.ArgumentMatchers.anyBoolean());
    }
}
