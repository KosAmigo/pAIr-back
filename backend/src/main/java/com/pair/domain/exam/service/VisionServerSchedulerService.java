package com.pair.domain.exam.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 추론 서버 자동 끄기 주기 점검. 응시자 0명이 1시간 이어지면 끈다. RunPod 키가 없으면 아무것도 하지 않는다.
 * 테스트에서는 pair.exam.scheduler-enabled=false 로 끄고 {@link VisionServerService#autoStopTick()} 을 직접 부른다.
 * 서버가 여러 대가 되면 분산 잠금이 필요하다 (지금은 한 대 기준).
 */
@Component
@ConditionalOnProperty(name = "pair.exam.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class VisionServerSchedulerService {
    private static final Logger log = LoggerFactory.getLogger(VisionServerSchedulerService.class);

    private final VisionServerService server;

    public VisionServerSchedulerService(VisionServerService server) {
        this.server = server;
    }

    @Scheduled(fixedDelayString = "${pair.vision.runpod.auto-stop-interval-ms:30000}", initialDelay = 30_000)
    public void autoStop() {
        try {
            server.autoStopTick();
        } catch (RuntimeException e) {
            log.error("추론 서버 자동 끄기 점검 실패", e);
        }
    }
}
