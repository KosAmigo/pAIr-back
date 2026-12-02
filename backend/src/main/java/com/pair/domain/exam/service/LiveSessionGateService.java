package com.pair.domain.exam.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.exam.repository.ExamSessionRepository;

/**
 * 배포 금지 확인(블루그린). 진행 중이거나 곧 시작하는 실전 회차가 있으면 배포를 기다리거나 멈추게, 배포 스크립트가 읽는다.
 * 감독 WebSocket(/ws/proctor)·서버 추론(/ws/vision)의 방, 짝 코드, 상시 저장 버퍼는 서버 메모리에 있어서
 * 전환하면 블루에 붙은 연결이 끊기고 최대 10초 분의 사진을 잃는다. 이 확인이 그 겹침을 피하는 유일한 장치다.
 *
 * 관리 포트(기본 8181)의 /actuator/livesessions?within=10 로만 열린다. 이 포트는 서버 밖으로 열지 않는다(docker-compose.prod.yml).
 * live: 시작했고 아직 닫히지 않은 회차(종료 시각이 막 지나 자동 제출 처리를 기다리는 회차 포함)
 * startingSoon: within 분 안에 시작하는 회차(전환하는 동안 응시자가 입장하지 않게)
 * blocked: live 나 startingSoon 이 하나라도 있으면 true
 */
@Component
@Endpoint(id = "livesessions")
public class LiveSessionGateService {

    static final int DEFAULT_WITHIN_MINUTES = 10;
    static final int MAX_WITHIN_MINUTES = 24 * 60;

    public record Gate(long live, long serverVision, long startingSoon, boolean blocked, int withinMinutes) {}

    private final ExamSessionRepository sessions;
    private final Clock clock;

    public LiveSessionGateService(ExamSessionRepository sessions, Clock clock) {
        this.sessions = sessions;
        this.clock = clock;
    }

    @ReadOperation
    @Transactional(readOnly = true)
    public Gate gate(@Nullable Integer within) {
        int minutes = within == null ? DEFAULT_WITHIN_MINUTES : Math.max(0, Math.min(within, MAX_WITHIN_MINUTES));
        Instant now = clock.instant();
        long live = sessions.countInProgress(now);
        long vision = sessions.countInProgressServerVision(now);
        long soon = minutes == 0 ? 0 : sessions.countStartingBetween(now.plusMillis(1), now.plus(Duration.ofMinutes(minutes)));
        return new Gate(live, vision, soon, live > 0 || soon > 0, minutes);
    }
}
