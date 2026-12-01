package com.pair.domain.exam.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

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

/**
 * 관리자 콘솔의 추론 서버(RunPod Pod) 켜기·끄기. 서버 한 대 기준이라 Pod 하나만 다룬다.
 * 상태 = RunPod Pod 상태 + 추론 서버 /readyz(modelsLoaded·gpu) + 이 Pod 의 주소 자동 등록(/internal/vision/register).
 * 준비됨은 셋이 모두 맞을 때만이다. 끄기는 Pod 를 Terminate(완전 삭제)한다.
 * 응시자 0명이 autoStopIdleMinutes(기본 1시간) 이어지면 {@link #autoStopTick()} 이 자동으로 끈다.
 * 상태는 메모리에 두고, 백엔드가 다시 시작하면 같은 이름의 Pod 를 RunPod 에서 다시 찾는다. 서버가 여러 대가 되면 공유 저장소가 필요하다.
 * 비밀(API 키, 추론 서버 키)은 응답·로그에 남기지 않는다.
 */
@Service
public class VisionServerService {
    private static final Logger log = LoggerFactory.getLogger(VisionServerService.class);
    /** RunPod 조회를 이 간격 안에서는 다시 하지 않는다 (화면이 몇 초마다 물어도 RunPod 를 덜 부른다) */
    private static final Duration CACHE = Duration.ofSeconds(3);
    /** 켜진 Pod 를 이름으로 다시 찾는 최소 간격 */
    private static final Duration DISCOVER_EVERY = Duration.ofSeconds(30);
    /** 끄는 중인데 Pod 가 남아 있으면 이 시간 뒤에 종료를 다시 요청한다 */
    private static final Duration STOP_RETRY = Duration.ofMinutes(3);
    private static final double BILLING_DECIMALS = 10_000.0;

    private final RunPodClient runpod;
    private final RunPodProperties props;
    private final InferenceEndpoint endpoint;
    private final VisionReadyProbe probe;
    private final ExamParticipantRepository participants;
    private final Clock clock;

    private String podId;
    private Pod pod;
    private Instant fetchedAt = Instant.MIN;
    private Instant discoveredAt = Instant.MIN;
    private boolean stopping;
    private Instant stoppingSince;
    private String lastError;
    private Instant idleSince;
    private boolean everReady;
    private Boolean lastProbe;
    private Instant probedAt = Instant.MIN;

    public VisionServerService(RunPodClient runpod, RunPodProperties props, InferenceEndpoint endpoint, VisionReadyProbe probe,
            ExamParticipantRepository participants, Clock clock) {
        this.runpod = runpod;
        this.props = props;
        this.endpoint = endpoint;
        this.probe = probe;
        this.participants = participants;
        this.clock = clock;
    }

    public synchronized VisionServerStatusResponse status() {
        Instant now = clock.instant();
        refresh(now, false);
        long active = activeParticipants(now);
        observeIdle(now, active);
        return build(now, active);
    }

    /** 켜기. 이미 있으면 새로 만들지 않고 현재 상태를 돌려준다 */
    public synchronized VisionServerStatusResponse start() {
        if (!props.configured()) {
            throw new CodedException(HttpStatus.SERVICE_UNAVAILABLE, "RUNPOD_NOT_CONFIGURED", "추론 서버 켜기 설정(RunPod 키·Global 볼륨 ID·GPU 목록·콜백 주소)이 비어 있습니다.");
        }
        Instant now = clock.instant();
        refresh(now, true);
        if (pod == null && lastError != null && !lastError.startsWith(DISCOVERY_FAILED)) lastError = null;
        if (pod == null && lastError == null) {
            try {
                Pod created = runpod.create(props.gpuIds(), props.callbackUrl());
                adopt(created, now);
                idleSince = now;
                everReady = false;
                lastProbe = null;
                stopping = false;
            } catch (RunPodException e) {
                lastError = e.getMessage();
                log.warn("추론 서버 켜기 실패: {}", e.getMessage());
            }
        }
        return build(now, activeParticipants(now));
    }

    /** 끄기. 시험 중인 응시자가 있고 force 가 아니면 {@link VisionServerBusyException} */
    public synchronized VisionServerStatusResponse stop(boolean force) {
        Instant now = clock.instant();
        refresh(now, true);
        long active = activeParticipants(now);
        if (pod != null && !stopping && active > 0 && !force) throw new VisionServerBusyException(active);
        if (pod == null) {
            lastError = null;
        } else if (!stopping) {
            terminate(now, "관리자 요청" + (force ? "(강제)" : ""));
        }
        return build(now, active);
    }

    /**
     * 자동 끄기 점검 (스케줄러가 부른다). 응시자가 있으면 0명 시작 시각을 지우고, 0명이 idleMinutes 이어지면 끈다.
     * 끄는 중인데 Pod 가 남아 있으면 종료를 다시 요청한다.
     */
    public synchronized void autoStopTick() {
        if (!props.hasApiKey()) return;
        Instant now = clock.instant();
        refresh(now, false);
        if (pod == null) return;
        if (stopping) {
            if (Duration.between(stoppingSince, now).compareTo(STOP_RETRY) > 0) terminate(now, "종료 재시도");
            return;
        }
        observeIdle(now, activeParticipants(now));
        if (!props.autoStopEnabled() || idleSince == null) return;
        if (Duration.between(idleSince, now).compareTo(Duration.ofMinutes(props.autoStopIdleMinutes())) >= 0) {
            terminate(now, "응시자 0명이 " + props.autoStopIdleMinutes() + "분 이어짐(자동)");
        }
    }

    // ---- 내부 ----

    private static final String DISCOVERY_FAILED = "RunPod 상태를 확인하지 못했습니다";

    private void terminate(Instant now, String reason) {
        try {
            runpod.terminate(podId);
            stopping = true;
            if (stoppingSince == null) stoppingSince = now;
            lastError = null;
            log.info("추론 서버 종료 요청: 사유={}, pod={}", reason, podId);
        } catch (RunPodException e) {
            lastError = "종료 요청 실패: " + e.getMessage();
            log.warn("추론 서버 종료 실패: {}", e.getMessage());
        }
    }

    private void adopt(Pod p, Instant now) {
        podId = p.id();
        pod = p;
        fetchedAt = now;
    }

    private void clearPod() {
        podId = null;
        pod = null;
        stopping = false;
        stoppingSince = null;
        idleSince = null;
        everReady = false;
        lastProbe = null;
        if (lastError == null || !lastError.startsWith(DISCOVERY_FAILED)) lastError = null;
    }

    /** RunPod 에서 Pod 상태를 새로 읽는다. 읽지 못하면 이전 값을 유지하고, 아예 모르는 상태면 오류로 보이게 한다 */
    private void refresh(Instant now, boolean force) {
        if (!props.hasApiKey()) return;
        try {
            if (podId == null) {
                if (!force && Duration.between(discoveredAt, now).compareTo(DISCOVER_EVERY) < 0) return;
                discoveredAt = now;
                Optional<Pod> found = findByName(runpod.list());
                if (found.isPresent()) adopt(found.get(), now);
                if (lastError != null && lastError.startsWith(DISCOVERY_FAILED)) lastError = null;
                return;
            }
            if (!force && Duration.between(fetchedAt, now).compareTo(CACHE) < 0) return;
            Optional<Pod> current = runpod.get(podId);
            if (current.isEmpty() || "TERMINATED".equals(current.get().status())) {
                clearPod();
            } else {
                pod = current.get();
            }
            fetchedAt = now;
        } catch (RunPodException e) {
            log.warn("RunPod 상태 조회 실패: {}", e.getMessage());
            if (podId == null) lastError = DISCOVERY_FAILED + " (" + e.getMessage() + ")";
        }
    }

    private Optional<Pod> findByName(List<Pod> pods) {
        return pods.stream().filter(p -> props.podName().equals(p.name()) && !"TERMINATED".equals(p.status()))
                .max(Comparator.comparing(p -> p.createdAt() == null ? Instant.MIN : p.createdAt()));
    }

    private long activeParticipants(Instant now) {
        return participants.countServerVisionActive(now);
    }

    private void observeIdle(Instant now, long active) {
        if (pod == null || stopping) {
            idleSince = null;
        } else if (active > 0) {
            idleSince = null;
        } else if (idleSince == null) {
            idleSince = now;
        }
    }

    /** 이 Pod 가 /readyz 에 준비됨으로 답하고, 이 Pod 의 주소가 백엔드에 등록되어 있는지 (결과는 잠깐 캐시) */
    private boolean ready(Instant now) {
        if (lastProbe != null && Duration.between(probedAt, now).compareTo(CACHE) < 0) return lastProbe;
        String registered = endpoint.registeredUrl();
        boolean ok = !registered.isEmpty() && registered.startsWith("https://" + podId + "-") && probe.isReady(registered);
        lastProbe = ok;
        probedAt = now;
        if (ok) everReady = true;
        return ok;
    }

    private VisionServerStatusResponse build(Instant now, long active) {
        if (pod == null) {
            return new VisionServerStatusResponse(lastError == null ? State.OFF : State.ERROR, lastError, null, 0, null, null, null, active, null, null);
        }
        Instant startedAt = pod.startedAt() != null ? pod.startedAt() : pod.createdAt();
        long uptime = startedAt == null ? 0 : Math.max(0, Duration.between(startedAt, now).getSeconds());
        Double cost = pod.costPerHour();
        Double spent = cost == null ? null : Math.round(cost * uptime / 3600.0 * BILLING_DECIMALS) / BILLING_DECIMALS;
        Instant autoStopAt = idleSince == null || stopping || !props.autoStopEnabled() ? null
                : idleSince.plus(Duration.ofMinutes(props.autoStopIdleMinutes()));

        State state;
        String error = null;
        if (stopping) {
            state = State.STOPPING;
        } else if (lastError != null) {
            state = State.ERROR;
            error = lastError;
        } else if ("ERROR".equals(pod.status()) || "EXITED".equals(pod.status())) {
            state = State.ERROR;
            error = "Pod 가 " + ("ERROR".equals(pod.status()) ? "오류" : "종료") + " 상태입니다. 끄기를 누른 뒤 다시 켜세요.";
        } else if ("RUNNING".equals(pod.status()) && ready(now)) {
            state = State.READY;
        } else if (everReady && "RUNNING".equals(pod.status())) {
            state = State.ERROR;
            error = "추론 서버가 응답하지 않습니다.";
        } else if (startedAt != null && Duration.between(pod.createdAt() != null ? pod.createdAt() : startedAt, now)
                .compareTo(Duration.ofMinutes(props.bootTimeoutMinutes())) > 0) {
            state = State.ERROR;
            error = "켠 지 " + props.bootTimeoutMinutes() + "분이 지나도 준비되지 않았습니다. 끄기를 누른 뒤 다시 켜세요.";
        } else {
            state = State.STARTING;
        }
        return new VisionServerStatusResponse(state, error, startedAt, uptime, cost, spent, pod.gpuName(), active, idleSince, autoStopAt);
    }
}
