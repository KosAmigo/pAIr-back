package com.pair.domain.credit.service;

import java.time.Duration;
import java.time.Instant;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 승인 자동 재확인. 토스는 결제를 승인했는데 우리 쪽 크레딧 지급을 끝내지 못해 CONFIRMING 으로 남은 주문을 5분마다 이어서 처리한다.
 * 사용자가 "결제 다시 확인"을 누르지 않아도 돈만 나가고 크레딧이 없는 상태가 오래 가지 않게 하려는 것이다.
 * 정상 요청은 토스 시간 제한을 다 써도 1분 안에 끝나므로 2분 넘게 남은 것만 본다(진행 중인 요청과 겹치지 않게). 한 번에 최대 20건.
 * 같은 주문을 두 서버가 겹쳐 처리해도 승인 요청은 같은 멱등 키를 쓰고 지급은 행 잠금과 상태 확인으로 한 번만 된다.
 * 1시간이 넘도록 못 끝낸 주문이 있으면 오류 로그로 알린다(직접 확인이 필요하다).
 */
@Component
@Slf4j
@ConditionalOnProperty(name = "pair.toss.confirmation-recheck-enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class CreditConfirmationRecheckService {
    static final Duration STALE_AFTER = Duration.ofMinutes(2);
    static final Duration ALERT_AFTER = Duration.ofHours(1);
    static final int BATCH = 20;

    private final CreditPurchaseService purchases;

    @Scheduled(fixedDelay = 300_000, initialDelay = 150_000)
    @SchedulerLock(name = "creditConfirmationRecheck", lockAtMostFor = "PT10M", lockAtLeastFor = "PT4M")
    public void recheck() {
        Instant now = Instant.now();
        purchases.recheckStaleConfirmations(now.minus(STALE_AFTER), BATCH);
        long lingering = purchases.countLingeringConfirmations(now.minus(ALERT_AFTER));
        if (lingering > 0) {
            log.error("결제 승인 후 크레딧 지급을 {}건이 1시간 넘게 끝내지 못했습니다. 직접 확인이 필요합니다", lingering);
        }
    }
}
