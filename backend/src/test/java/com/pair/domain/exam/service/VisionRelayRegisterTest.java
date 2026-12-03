package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.service.VisionRelayService.Room;
import com.pair.global.config.ExamProperties;
import com.pair.global.config.VisionProperties;
import com.pair.infra.ai.InferenceClient;

class VisionRelayRegisterTest {
    private InferenceClient inference;
    private VisionRelayService relay;

    @BeforeEach
    void setUp() {
        inference = mock(InferenceClient.class);
        relay = new VisionRelayService(mock(VisionSessionService.class), mock(StreamRecorderService.class), inference,
                mock(VisionHealthService.class), mock(SupervisionPauseService.class), mock(VisionProperties.class),
                mock(ExamProperties.class), new ObjectMapper(), Clock.systemUTC());
    }

    private Room room() {
        Room room = new Room(1L, 2L, "KEY", "CODE", Long.MAX_VALUE);
        room.examSinceMs = 5_000L;
        return room;
    }

    @Test
    @DisplayName("처음부터 시험 모드인 방은 start(EXAM) 이 받아들여진 뒤 모드 전환도 한 번 보낸다")
    void examRoomSendsChangeModeAfterStart() {
        when(inference.start(eq("KEY"), eq(InferenceClient.Mode.EXAM), anyLong(), anyBoolean()))
                .thenReturn(InferenceClient.StartResult.ACCEPTED);
        when(inference.changeMode("KEY", 5_000L)).thenReturn(true);
        Room room = room();

        relay.registerSession(room, true, false);

        verify(inference).changeMode("KEY", 5_000L);
        assertThat(room.started).isTrue();
    }

    @Test
    @DisplayName("입장 점검 중인 방은 모드 전환을 보내지 않는다")
    void checkRoomDoesNotChangeMode() {
        when(inference.start(eq("KEY"), eq(InferenceClient.Mode.CHECK), anyLong(), anyBoolean()))
                .thenReturn(InferenceClient.StartResult.ACCEPTED);
        Room room = room();

        relay.registerSession(room, false, false);

        verify(inference, never()).changeMode(eq("KEY"), anyLong());
        assertThat(room.started).isTrue();
    }

    @Test
    @DisplayName("자리가 없어 start 가 거절되면 모드 전환도 보내지 않는다")
    void rejectedStartSkipsChangeMode() {
        when(inference.start(eq("KEY"), eq(InferenceClient.Mode.EXAM), anyLong(), anyBoolean()))
                .thenReturn(InferenceClient.StartResult.OVER_CAPACITY);
        Room room = room();

        relay.registerSession(room, true, false);

        verify(inference, never()).changeMode(eq("KEY"), anyLong());
        assertThat(room.started).isFalse();
        assertThat(room.noCapacity).isTrue();
    }

    @Test
    @DisplayName("모드 전환이 실패하면 다시 등록하도록 started 를 내린다")
    void failedChangeModeRetriesRegistration() {
        when(inference.start(eq("KEY"), eq(InferenceClient.Mode.EXAM), anyLong(), anyBoolean()))
                .thenReturn(InferenceClient.StartResult.ACCEPTED);
        when(inference.changeMode("KEY", 5_000L)).thenThrow(new IllegalStateException("down"));
        Room room = room();

        relay.registerSession(room, true, false);

        assertThat(room.started).isFalse();
    }
}
