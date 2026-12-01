package com.pair.domain.exam.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.pair.domain.exam.dto.VisionServerStatusResponse.State;

/**
 * 추론 서버 켜기 요청 주기 점검: 종료된 회차의 요청을 지우고, 서버가 준비됨이면 대기 요청을 처리됨으로 바꾼다.
 * 서버 상태는 읽기만 하고 켜거나 끄지 않는다. 대기 요청이 없으면 추론 서버 상태를 묻지 않는다.
 */
@Component
@ConditionalOnProperty(name = "pair.exam.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class VisionServerRequestSchedulerService {
    private static final Logger log = LoggerFactory.getLogger(VisionServerRequestSchedulerService.class);

    private final VisionServerRequestService requests;
    private final VisionServerService server;

    public VisionServerRequestSchedulerService(VisionServerRequestService requests, VisionServerService server) {
        this.requests = requests;
        this.server = server;
    }

    @Scheduled(fixedDelayString = "${pair.vision.runpod.request-tick-interval-ms:30000}", initialDelay = 30_000)
    public void tick() {
        try {
            tickOnce();
        } catch (RuntimeException e) {
            log.error("추론 서버 켜기 요청 점검 실패", e);
        }
    }

    /** 테스트에서 직접 부른다 */
    public void tickOnce() {
        requests.purgeEnded();
        if (!requests.hasPending()) return;
        if (server.status().state() == State.READY) {
            int handled = requests.markAllHandled();
            log.info("추론 서버가 준비되어 켜기 요청 {}건을 처리됨으로 바꿈", handled);
        }
    }
}
