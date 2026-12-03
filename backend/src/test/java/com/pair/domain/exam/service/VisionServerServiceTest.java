package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pair.domain.exam.dto.VisionServerStatusResponse;
import com.pair.domain.exam.dto.VisionServerStatusResponse.State;
import com.pair.domain.exam.exception.VisionServerBusyException;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.global.config.RunPodProperties;
import com.pair.global.error.CodedException;
import com.pair.infra.ai.InferenceEndpoint;
import com.pair.infra.ai.RunPodClient;
import com.pair.infra.ai.RunPodClient.Pod;
import com.pair.infra.ai.RunPodException;
import com.pair.infra.ai.VisionReadyProbe;

/** 추론 서버 콘솔: 상태 전이, 끄기 경고·강제, 1시간 자동 끄기, 비밀 미노출. RunPod 는 목이라 실제 호출·과금은 없다 */
class VisionServerServiceTest {

    static final String API_KEY = "rp_SECRET_api_key_value";
    static final String POD = "abc123def456";
    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    static final class MutableClock extends Clock {
        Instant now = T0;
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    RunPodClient runpod = mock(RunPodClient.class);
    ExamParticipantRepository participants = mock(ExamParticipantRepository.class);
    InferenceEndpoint endpoint = mock(InferenceEndpoint.class);
    VisionReadyProbe probe = mock(VisionReadyProbe.class);
    MutableClock clock = new MutableClock();
    VisionServerService service;

    static RunPodProperties props(String apiKey) {
        return new RunPodProperties(apiKey, null, "reg-auth-id", "vol-123", null, List.of("GPU-A", "GPU-B"), null, 0, null, null,
                "https://kosamigo.duckdns.org/internal/vision/events", null, null, true, 60, 30_000, 10);
    }

    Pod pod(String status, Instant startedAt) {
        return new Pod(POD, "pair-vision", status, 0.5, "NVIDIA L4", T0, startedAt);
    }

    @BeforeEach
    void setUp() {
        service = new VisionServerService(runpod, props(API_KEY), endpoint, probe, participants, clock);
        when(runpod.list()).thenReturn(List.of());
        when(participants.countServerVisionActive(any())).thenReturn(0L);
        when(endpoint.registeredUrl()).thenReturn("");
    }

    private void startAndRun() {
        when(runpod.create(anyList(), anyString())).thenReturn(pod("PROVISIONING", null));
        service.start();
        when(runpod.get(POD)).thenReturn(Optional.of(pod("RUNNING", T0)));
        clock.advance(Duration.ofSeconds(10));
    }

    @Test
    @DisplayName("Pod 가 없으면 OFF, 요금·GPU 는 비어 있다")
    void off() {
        VisionServerStatusResponse s = service.status();
        assertThat(s.state()).isEqualTo(State.OFF);
        assertThat(s.costPerHourUsd()).isNull();
        assertThat(s.gpuName()).isNull();
        assertThat(s.uptimeSeconds()).isZero();
    }

    @Test
    @DisplayName("켜기: Pod 를 만들면 STARTING, 이미 있으면 다시 만들지 않는다")
    void startIsIdempotent() {
        when(runpod.create(anyList(), anyString())).thenReturn(pod("PROVISIONING", null));
        assertThat(service.start().state()).isEqualTo(State.STARTING);
        when(runpod.get(POD)).thenReturn(Optional.of(pod("PROVISIONING", null)));
        assertThat(service.start().state()).isEqualTo(State.STARTING);
        verify(runpod, times(1)).create(anyList(), anyString());
    }

    @Test
    @DisplayName("Pod 가 RUNNING 이어도 /readyz 와 주소 등록이 모두 되기 전에는 STARTING, 되면 READY")
    void readyNeedsRegistrationAndReadyz() {
        startAndRun();
        assertThat(service.status().state()).isEqualTo(State.STARTING); // 등록 없음

        clock.advance(Duration.ofSeconds(5));
        when(endpoint.registeredUrl()).thenReturn("https://" + POD + "-8000.proxy.runpod.net");
        when(probe.isReady(anyString())).thenReturn(false);
        assertThat(service.status().state()).isEqualTo(State.STARTING); // 모델 로딩 전

        clock.advance(Duration.ofSeconds(5));
        when(probe.isReady(anyString())).thenReturn(true);
        VisionServerStatusResponse s = service.status();
        assertThat(s.state()).isEqualTo(State.READY);
        assertThat(s.gpuName()).isEqualTo("NVIDIA L4");
        assertThat(s.costPerHourUsd()).isEqualTo(0.5);
    }

    @Test
    @DisplayName("다른 Pod 의 옛 등록 주소로는 준비됨이 되지 않는다")
    void staleRegistrationIgnored() {
        startAndRun();
        when(endpoint.registeredUrl()).thenReturn("https://oldpodid9999-8000.proxy.runpod.net");
        when(probe.isReady(anyString())).thenReturn(true);
        assertThat(service.status().state()).isEqualTo(State.STARTING);
        verify(probe, never()).isReady(anyString());
    }

    @Test
    @DisplayName("켜진 시간과 요금은 RunPod 시간당 요금 × 켜진 시간")
    void costFromHourlyRate() {
        startAndRun();
        clock.advance(Duration.ofMinutes(30));
        VisionServerStatusResponse s = service.status();
        assertThat(s.startedAt()).isEqualTo(T0);
        assertThat(s.uptimeSeconds()).isEqualTo(1810);
        assertThat(s.costUsd()).isEqualTo(Math.round(0.5 * 1810 / 3600.0 * 10_000) / 10_000.0);
    }

    @Test
    @DisplayName("준비 제한 시간(10분)을 넘기면 ERROR, Pod 가 ERROR 상태여도 ERROR")
    void bootTimeoutAndPodError() {
        startAndRun();
        clock.advance(Duration.ofMinutes(11));
        VisionServerStatusResponse s = service.status();
        assertThat(s.state()).isEqualTo(State.ERROR);
        assertThat(s.errorReason()).contains("10분");

        when(runpod.get(POD)).thenReturn(Optional.of(pod("ERROR", T0)));
        clock.advance(Duration.ofSeconds(5));
        assertThat(service.status().state()).isEqualTo(State.ERROR);
    }

    @Test
    @DisplayName("만들기 실패(GPU 여유 없음 등)는 ERROR + 사유, 다시 켜면 다시 시도")
    void createFailureIsError() {
        when(runpod.create(anyList(), anyString())).thenThrow(new RunPodException("지금 사용할 수 있는 GPU 가 없습니다. 잠시 후 다시 켜 주세요.", 400,
                "모든 GPU 종류로 Pod 를 만들지 못했습니다. 마지막 사유: Pod 생성 실패 (HTTP 400): no capacity"));
        VisionServerStatusResponse s = service.start();
        assertThat(s.state()).isEqualTo(State.ERROR);
        assertThat(s.errorReason()).isEqualTo("지금 사용할 수 있는 GPU 가 없습니다. 잠시 후 다시 켜 주세요.");

        org.mockito.Mockito.doReturn(pod("PROVISIONING", null)).when(runpod).create(anyList(), anyString());
        assertThat(service.start().state()).isEqualTo(State.STARTING);
    }

    private void failCreate() {
        when(runpod.create(anyList(), anyString())).thenThrow(new RunPodException("지금 사용할 수 있는 GPU 가 없습니다. 잠시 후 다시 켜 주세요.", 400, "no capacity"));
    }

    @Test
    @DisplayName("켜기 실패 뒤 같은 이름의 Pod 가 나타나면 오류 없이 STARTING, 준비되면 READY")
    void startErrorClearedWhenPodAppears() {
        failCreate();
        assertThat(service.start().state()).isEqualTo(State.ERROR);

        clock.advance(Duration.ofSeconds(31));
        when(runpod.list()).thenReturn(List.of(pod("RUNNING", T0)));
        when(runpod.get(POD)).thenReturn(Optional.of(pod("RUNNING", T0)));
        VisionServerStatusResponse s = service.status();
        assertThat(s.state()).isEqualTo(State.STARTING);
        assertThat(s.errorReason()).isNull();

        clock.advance(Duration.ofSeconds(5));
        when(endpoint.registeredUrl()).thenReturn("https://" + POD + "-8000.proxy.runpod.net");
        when(probe.isReady(anyString())).thenReturn(true);
        s = service.status();
        assertThat(s.state()).isEqualTo(State.READY);
        assertThat(s.errorReason()).isNull();
    }

    @Test
    @DisplayName("Pod 가 없으면 켜기 실패 메시지가 그대로 보인다")
    void startErrorKeptWithoutPod() {
        failCreate();
        service.start();
        clock.advance(Duration.ofSeconds(31));
        VisionServerStatusResponse s = service.status();
        assertThat(s.state()).isEqualTo(State.ERROR);
        assertThat(s.errorReason()).isEqualTo("지금 사용할 수 있는 GPU 가 없습니다. 잠시 후 다시 켜 주세요.");
    }

    @Test
    @DisplayName("종료 요청 실패 메시지는 Pod 가 있어도 유지된다")
    void stopErrorKeptWithPod() {
        startAndRun();
        org.mockito.Mockito.doThrow(new RunPodException("종료하지 못했습니다.", 500, "boom")).when(runpod).terminate(POD);
        VisionServerStatusResponse s = service.stop(true);
        assertThat(s.state()).isEqualTo(State.ERROR);
        assertThat(s.errorReason()).contains("종료 요청 실패");

        clock.advance(Duration.ofSeconds(5));
        s = service.status();
        assertThat(s.state()).isEqualTo(State.ERROR);
        assertThat(s.errorReason()).contains("종료 요청 실패");
    }

    @Test
    @DisplayName("끄기: 응시자가 있으면 409 용 예외, force 면 Terminate 후 STOPPING, Pod 가 사라지면 OFF")
    void stopWarnsAndForces() {
        startAndRun();
        when(participants.countServerVisionActive(any())).thenReturn(3L);

        assertThatThrownBy(() -> service.stop(false)).isInstanceOf(VisionServerBusyException.class)
                .satisfies(e -> assertThat(((VisionServerBusyException) e).activeParticipants()).isEqualTo(3));
        verify(runpod, never()).terminate(anyString());

        VisionServerStatusResponse s = service.stop(true);
        verify(runpod).terminate(POD);
        assertThat(s.state()).isEqualTo(State.STOPPING);
        assertThat(s.activeParticipants()).isEqualTo(3);

        clock.advance(Duration.ofSeconds(10));
        when(runpod.get(POD)).thenReturn(Optional.empty());
        assertThat(service.status().state()).isEqualTo(State.OFF);
    }

    @Test
    @DisplayName("응시자가 0명이면 force 없이 바로 끌 수 있고, 두 번 눌러도 Terminate 는 한 번")
    void stopWithoutParticipants() {
        startAndRun();
        assertThat(service.stop(false).state()).isEqualTo(State.STOPPING);
        service.stop(false);
        verify(runpod, times(1)).terminate(POD);
    }

    @Test
    @DisplayName("Pod 가 없을 때 끄기는 아무 일도 하지 않고 OFF")
    void stopWhenOff() {
        assertThat(service.stop(false).state()).isEqualTo(State.OFF);
        verify(runpod, never()).terminate(anyString());
    }

    @Test
    @DisplayName("자동 끄기: 응시자 0명이 1시간 이어지면 끈다 (59분에는 끄지 않는다)")
    void autoStopAfterOneHourIdle() {
        startAndRun();
        service.autoStopTick(); // 0명 상태 확인

        clock.advance(Duration.ofMinutes(59));
        service.autoStopTick();
        verify(runpod, never()).terminate(anyString());
        VisionServerStatusResponse before = service.status();
        assertThat(before.idleSince()).isNotNull();
        assertThat(before.autoStopAt()).isEqualTo(before.idleSince().plus(Duration.ofHours(1)));

        clock.advance(Duration.ofMinutes(2));
        service.autoStopTick();
        verify(runpod).terminate(POD);
        assertThat(service.status().state()).isEqualTo(State.STOPPING);
    }

    @Test
    @DisplayName("자동 끄기: 중간에 응시자가 있으면 0명 시간이 처음부터 다시 센다")
    void activeParticipantsResetIdleClock() {
        startAndRun();
        service.autoStopTick();
        clock.advance(Duration.ofMinutes(50));
        when(participants.countServerVisionActive(any())).thenReturn(1L);
        service.autoStopTick();
        assertThat(service.status().idleSince()).isNull();

        clock.advance(Duration.ofMinutes(20)); // 0명이 된 지 20분
        when(participants.countServerVisionActive(any())).thenReturn(0L);
        service.autoStopTick();
        clock.advance(Duration.ofMinutes(40));
        service.autoStopTick();
        verify(runpod, never()).terminate(anyString());

        clock.advance(Duration.ofMinutes(21));
        service.autoStopTick();
        verify(runpod).terminate(POD);
    }

    @Test
    @DisplayName("자동 끄기를 설정으로 끌 수 있다")
    void autoStopCanBeDisabled() {
        RunPodProperties off = new RunPodProperties(API_KEY, null, "", "vol-123", null, List.of("GPU-A"), null, 0, null, null, "https://cb", null, null, false, 60, 0, 0);
        service = new VisionServerService(runpod, off, endpoint, probe, participants, clock);
        when(runpod.create(anyList(), anyString())).thenReturn(pod("PROVISIONING", null));
        service.start();
        when(runpod.get(POD)).thenReturn(Optional.of(pod("RUNNING", T0)));
        clock.advance(Duration.ofHours(3));
        service.autoStopTick();
        verify(runpod, never()).terminate(anyString());
    }

    @Test
    @DisplayName("백엔드가 다시 시작해도 같은 이름의 Pod 를 찾아 이어서 다룬다 (중복 생성 없음)")
    void rediscoversPodByName() {
        when(runpod.list()).thenReturn(List.of(new Pod("other", "something-else", "RUNNING", 1.0, "X", T0, T0), pod("RUNNING", T0)));
        when(runpod.get(POD)).thenReturn(Optional.of(pod("RUNNING", T0)));
        assertThat(service.status().state()).isEqualTo(State.STARTING);
        service.start();
        verify(runpod, never()).create(anyList(), anyString());
    }

    @Test
    @DisplayName("RunPod 키가 없으면 상태는 OFF 이고 RunPod 를 부르지 않으며, 켜기는 503")
    void notConfigured() {
        service = new VisionServerService(runpod, props(""), endpoint, probe, participants, clock);
        assertThat(service.status().state()).isEqualTo(State.OFF);
        service.autoStopTick();
        verify(runpod, never()).list();
        assertThatThrownBy(() -> service.start()).isInstanceOf(CodedException.class)
                .satisfies(e -> assertThat(((CodedException) e).status().value()).isEqualTo(503));
    }

    @Test
    @DisplayName("콜백 주소가 비어 있으면 켜기는 설정 오류(503)이고 Pod 를 만들지 않는다. 볼륨·레지스트리 인증은 없어도 된다")
    void missingCallbackUrl() {
        RunPodProperties noCallback = new RunPodProperties(API_KEY, null, "", "", null, List.of("GPU-A"), null, 0, null, null,
                "", null, null, false, 60, 0, 0);
        assertThat(noCallback.configured()).isFalse();
        assertThat(new RunPodProperties(API_KEY, null, "", "", null, List.of("GPU-A"), null, 0, null, null,
                "https://cb", null, null, false, 60, 0, 0).configured()).isTrue();
        service = new VisionServerService(runpod, noCallback, endpoint, probe, participants, clock);
        assertThatThrownBy(() -> service.start()).isInstanceOf(CodedException.class)
                .satisfies(e -> assertThat(((CodedException) e).status().value()).isEqualTo(503));
        verify(runpod, never()).create(anyList(), anyString());
    }

    @Test
    @DisplayName("상태 응답 JSON·설정 문자열 어디에도 API 키가 없다")
    void noSecretsExposed() throws Exception {
        startAndRun();
        String json = new ObjectMapper().registerModule(new JavaTimeModule()).writeValueAsString(service.status());
        assertThat(json).doesNotContain(API_KEY).doesNotContain("Bearer").doesNotContain("RUNPOD_SECRET");
        assertThat(props(API_KEY).toString()).doesNotContain(API_KEY);
    }
}
