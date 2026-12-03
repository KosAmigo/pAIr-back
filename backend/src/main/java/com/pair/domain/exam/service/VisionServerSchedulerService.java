package com.pair.domain.exam.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 추론 서버 자동 끄기 주기 점검. 응시자 0명이 1시간 이어지면 끈다. RunPod 키가 없으면 아무것도 하지 않는다.
 * 테스트에서는 pair.exam.scheduler-enabled=false 로 끄고 {@link VisionServerService#autoStopTick()} 을 직접 부른다.
 * 블루그린 배포 중에는 서버 두 대가 함께 떠 있으므로 ShedLock 으로 한 대만 돈다(두 대가 같이 끄기를 부르지 않게).
 */
@Component
@ConditionalOnProperty(name = "pair.exam.scheduler-enabled", havingValue = "true", matchIfMissing = true)
@Slf4j
@RequiredArgsConstructor
public class VisionServerSchedulerService {
    private final VisionServerService server;

    @Scheduled(fixedDelayString = "${pair.vision.runpod.auto-stop-interval-ms:30000}", initialDelay = 30_000)
    @SchedulerLock(name = "visionServerAutoStop", lockAtMostFor = "PT2M", lockAtLeastFor = "PT20S")
    public void autoStop() {
        try {
            server.autoStopTick();
        } catch (RuntimeException e) {
            log.error("추론 서버 자동 끄기 점검 실패", e);
        }
    }
}
