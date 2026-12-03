package com.pair.domain.exam.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

import com.pair.domain.exam.dto.VisionServerStatusResponse.State;

/**
 * 추론 서버 켜기 요청 주기 점검: 종료된 회차의 요청을 지우고, 서버가 준비됨이면 대기 요청을 처리됨으로 바꾸고 회차 생성자에게 알린다(메일 실패는 로그만 남기고 멈추지 않는다).
 * 서버 상태는 읽기만 하고 켜거나 끄지 않는다. 대기 요청이 없으면 추론 서버 상태를 묻지 않는다.
 * 블루그린 배포 중 두 대가 같은 준비 메일을 두 번 보내지 않게 ShedLock 으로 한 대만 돈다.
 */
@Component
@ConditionalOnProperty(name = "pair.exam.scheduler-enabled", havingValue = "true", matchIfMissing = true)
@Slf4j
@RequiredArgsConstructor
public class VisionServerRequestSchedulerService {
    private final VisionServerRequestService requests;
    private final VisionServerService server;
    private final VisionReadyMailService notices;

    @Scheduled(fixedDelayString = "${pair.vision.runpod.request-tick-interval-ms:30000}", initialDelay = 30_000)
    @SchedulerLock(name = "visionServerRequestTick", lockAtMostFor = "PT2M", lockAtLeastFor = "PT20S")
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
        if (!requests.hasPending() && !notices.hasUnnotified()) return;
        if (server.status().state() == State.READY) {
            int handled = requests.markAllHandled();
            if (handled > 0) log.info("추론 서버가 준비되어 켜기 요청 {}건을 처리됨으로 바꿈", handled);
            int sent = notices.sendAllUnnotified();
            if (sent > 0) log.info("추론 서버 준비 메일 {}건 발송", sent);
        }
    }
}
