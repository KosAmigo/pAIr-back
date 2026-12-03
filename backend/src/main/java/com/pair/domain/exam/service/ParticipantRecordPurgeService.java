package com.pair.domain.exam.service;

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
import com.pair.domain.attempt.service.AttemptContentPurgeService;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.global.config.RetentionProperties;
import com.pair.infra.storage.SnapshotStorage;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 실전 응시자 개인정보 파기. 입장 동의문에 적은 대로 회차가 끝난(취소했으면 취소한) 뒤 보관 기간(pair.retention.participant-record-days, 기본 1년)이
 * 지나면, 한 시간마다(ShedLock 으로 서버 한 대만) 그 회차의 대상자를 한 명씩 한 트랜잭션으로 처리한다.
 *
 * <ul>
 *   <li>바꾸는 것: 이름·이메일을 익명 값으로, 메일 발송 실패 사유(이메일이 섞일 수 있다)를 비운다</li>
 *   <li>비우는 것: 그 대상자 실전 응시의 채팅·편집 코드·채점 설명·리포트 대화 기록({@link AttemptContentPurgeService})</li>
 *   <li>지우는 것: 회차의 모든 대상자를 파기한 뒤에는 업로드한 대상자 CSV 원본 파일</li>
 *   <li>남기는 것: 응시 행, 점수, 회차 통계, 감독 이벤트와 동의·점검 기록의 수치(이름·이메일이 들어 있지 않다). 감독 사진 파일은 따로 짧은 보관 기간에 지워진다</li>
 * </ul>
 * 파기 시각(purged_at)이 있는 대상자는 다시 처리하지 않는다. 한 번에 처리하는 인원은 {@link #PARTICIPANTS_PER_RUN} 명이고 나머지는 다음 주기에 한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ParticipantRecordPurgeService {

    /** 한 번에 처리하는 대상자 수 (나머지는 다음 시간에) */
    static final int PARTICIPANTS_PER_RUN = 200;
    /** 한 번에 지우는 원본 파일 수 */
    private static final int CSV_PER_RUN = 20;

    private final ExamParticipantRepository participants;
    private final ExamSessionRepository sessions;
    private final AttemptRepository attempts;
    private final AttemptContentPurgeService content;
    private final SnapshotStorage storage;
    private final RetentionProperties props;
    private final TransactionTemplate tx;
    private final Clock clock;

    @Value("${pair.retention.purge-enabled:true}")
    private boolean enabled;

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 900_000)
    @SchedulerLock(name = "participantRecordPurge", lockAtMostFor = "PT55M", lockAtLeastFor = "PT50M")
    public void purgeDue() {
        if (!enabled) return;
        try {
            int n = purge(clock.instant());
            if (n > 0) log.info("실전 응시자 {}명의 개인정보를 파기했습니다", n);
        } catch (RuntimeException e) {
            log.error("실전 응시자 개인정보를 파기하지 못했습니다", e);
        }
    }

    /** @return 이번에 파기한 대상자 수 (한 명이 실패해도 나머지는 계속한다) */
    public int purge(Instant now) {
        Instant cutoff = now.minus(Duration.ofDays(props.participantRecordDays()));
        int done = 0;
        for (Long id : participants.findDueForPurge(cutoff, PageRequest.of(0, PARTICIPANTS_PER_RUN)).stream().map(ExamParticipant::getId).toList()) {
            try {
                tx.executeWithoutResult(status -> purgeParticipant(id, now));
                done++;
            } catch (RuntimeException e) {
                log.warn("실전 응시자 {} 의 개인정보를 파기하지 못했습니다. 다음 주기에 다시 합니다", id, e);
            }
        }
        deleteCsvFiles(cutoff);
        return done;
    }

    private void purgeParticipant(Long participantId, Instant now) {
        ExamParticipant p = participants.findById(participantId).orElse(null);
        if (p == null || p.getPurgedAt() != null) return;
        List<Long> attemptIds = attempts.findIdsByParticipantId(participantId);
        content.blank(attemptIds);
        p.anonymize(now);
        participants.saveAndFlush(p);
    }

    /** 회차의 대상자를 모두 파기했으면 업로드 원본(이름·이메일 목록)을 지운다. 파일 삭제가 실패하면 키를 남겨 다음 주기에 다시 한다 */
    private void deleteCsvFiles(Instant cutoff) {
        for (ExamSession s : sessions.findCsvDueForPurge(cutoff, PageRequest.of(0, CSV_PER_RUN))) {
            try {
                storage.delete(s.getParticipantsCsvKey());
                tx.executeWithoutResult(status -> sessions.findById(s.getId()).ifPresent(ExamSession::clearParticipantsCsv));
            } catch (RuntimeException e) {
                log.warn("회차 {} 의 대상자 원본 파일을 지우지 못했습니다. 다음 주기에 다시 합니다", s.getId(), e);
            }
        }
    }
}
