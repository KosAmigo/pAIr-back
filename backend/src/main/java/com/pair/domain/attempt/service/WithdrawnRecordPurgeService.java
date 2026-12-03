package com.pair.domain.attempt.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.global.config.RetentionProperties;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 탈퇴한 회원의 응시 기록 파기. 탈퇴하면 개인정보만 익명화하고(AuthAccount.withdraw), 응시·채점 기록은 보관 기간(pair.retention.withdrawn-record-days, 기본 1년)
 * 동안 둔 뒤 이 서비스가 내용을 비운다. 한 시간마다(ShedLock 으로 서버 한 대만) 탈퇴한 지 보관 기간이 지난 회원을 찾아 한 명씩 한 트랜잭션으로 처리한다.
 * 내용을 비우는 범위는 {@link AttemptContentPurgeService} 참고. 응시 행, 점수, 크레딧 원장, MMR 기록은 남겨서 MMR 다시 계산과 통계가 그대로 돈다.
 * 그 회원의 응시는 지운 것으로 표시해 목록에서 숨긴다(재가입해도 빈 기록이 보이지 않게). 같은 이메일로 보관 기간 안에 재가입하면 기록이 그대로 돌아온다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawnRecordPurgeService {

    /** 한 번에 처리하는 회원 수 (나머지는 다음 시간에) */
    static final int USERS_PER_RUN = 50;

    private final AuthAccountRepository accounts;
    private final AttemptRepository attempts;
    private final AttemptContentPurgeService content;
    private final RetentionProperties props;
    private final TransactionTemplate tx;
    private final Clock clock;

    @Value("${pair.retention.purge-enabled:true}")
    private boolean enabled;

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 600_000)
    @SchedulerLock(name = "withdrawnRecordPurge", lockAtMostFor = "PT55M", lockAtLeastFor = "PT50M")
    public void purgeDue() {
        if (!enabled) return;
        try {
            int n = purge(clock.instant());
            if (n > 0) log.info("탈퇴한 회원 {}명의 응시 기록 내용을 비웠습니다", n);
        } catch (RuntimeException e) {
            log.error("탈퇴 회원 응시 기록을 비우지 못했습니다", e);
        }
    }

    /** @return 이번에 비운 회원 수 (한 명이 실패해도 나머지는 계속한다) */
    public int purge(Instant now) {
        Instant cutoff = now.minus(Duration.ofDays(props.withdrawnRecordDays()));
        int done = 0;
        for (AuthAccount due : accounts.findWithdrawnDue(cutoff, PageRequest.of(0, USERS_PER_RUN))) {
            try {
                tx.executeWithoutResult(status -> purgeUser(due.getId(), now));
                done++;
            } catch (RuntimeException e) {
                log.warn("탈퇴한 회원 {} 의 응시 기록을 비우지 못했습니다. 다음 주기에 다시 합니다", due.getId(), e);
            }
        }
        return done;
    }

    private void purgeUser(Long userId, Instant now) {
        AuthAccount account = accounts.findById(userId).orElse(null);
        // 처리하는 사이에 재가입했거나 이미 비웠으면 건드리지 않는다
        if (account == null || !"WITHDRAWN".equals(account.getMemberStatus()) || account.getRecordsPurgedAt() != null) return;
        List<Long> ids = attempts.findIdsByUserId(userId);
        content.blank(ids);
        // replaceReport·hideAllOfUser 는 영속성 컨텍스트를 비우므로 회원을 다시 읽어 표시한다. 표시를 hideAllOfUser 앞에 두면 그 flush 로 저장된다
        accounts.findById(userId).orElseThrow().markRecordsPurged(now);
        attempts.hideAllOfUser(userId, now);
    }
}
