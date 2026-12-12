package com.pair.domain.credit.service;

import java.time.Duration;
import java.time.Instant;

import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.credit.entity.CreditLedger;
import com.pair.domain.credit.repository.CreditLedgerRepository;

/**
 * 채팅 미리 차감(CHAT_HOLD)이 서버 중단이나 끊긴 응답으로 확정(CHAT_TURN)도 환불(CHAT_REFUND)도 안 된 채 남았을 때 돌려준다.
 * 확정은 답을 저장하는 트랜잭션 안에서 일어나므로, 오래 지나도 CHAT_HOLD 로 남은 행은 저장된 답이 없다. 10분마다 30분 넘은 것만 본다
 * (진행 중인 질문과 겹치지 않게). 한 번에 최대 50건. 환불은 차감 행 단위로 한 번만 된다.
 */
@Component
@Slf4j
public class CreditChatHoldCleanupService {
    static final Duration STALE_AFTER = Duration.ofMinutes(30);
    static final int BATCH = 50;

    private final CreditLedgerRepository ledger;
    private final CreditService credits;
    private final TransactionTemplate transactions;

    public CreditChatHoldCleanupService(CreditLedgerRepository ledger, CreditService credits, PlatformTransactionManager txManager) {
        this.ledger = ledger;
        this.credits = credits;
        this.transactions = new TransactionTemplate(txManager);
    }

    @Scheduled(fixedDelay = 600_000, initialDelay = 180_000)
    @SchedulerLock(name = "creditChatHoldCleanup", lockAtMostFor = "PT10M", lockAtLeastFor = "PT9M")
    public void refundStale() {
        refundStaleHolds(Instant.now().minus(STALE_AFTER), BATCH);
    }

    /** @return 돌려준 건수 */
    public int refundStaleHolds(Instant before, int limit) {
        int refunded = 0;
        for (CreditLedger hold : ledger.findStaleChatHolds(before, PageRequest.of(0, limit))) {
            try {
                transactions.executeWithoutResult(status -> credits.refundChat(hold.getUserId(), hold.getId()));
                refunded++;
            } catch (RuntimeException e) {
                log.warn("미확정 채팅 차감 환불 실패: ledgerId={} {}", hold.getId(), e.getMessage());
            }
        }
        if (refunded > 0) log.warn("미확정 채팅 차감 {}건을 돌려줬습니다", refunded);
        return refunded;
    }
}
