package com.pair.domain.exam.service;

import com.pair.domain.exam.exception.LinkExpiredException;
import jakarta.annotation.PostConstruct;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import com.pair.domain.exam.exception.ExamParticipantNotFoundException;
import com.pair.domain.exam.exception.ExamParticipantStateException;
import com.pair.domain.exam.exception.ExamSessionNotFoundException;
import com.pair.domain.exam.exception.ExamSessionStateException;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.entity.ProctorEvent;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.exam.repository.ProctorEventRepository;
import com.pair.domain.exam.dto.ParticipantResponse;
import com.pair.domain.exam.dto.RestoreAllResponse;

/**
 * 시험 중 연결 유예. 시작한 응시자의 시험 화면은 10초마다 신호를 보낸다 (heartbeat).
 * - 신호가 끊겼다 90초 넘어 돌아오면 CONNECTION_LOST (끊긴 시간과 함께) 를 남긴다.
 * - 마지막 신호 뒤 5분 안에 돌아오지 못하면 입장 링크를 만료시키고 LINK_EXPIRED 를 남긴다.
 * 돌아오지 않는 경우도 주기 점검(expireAbsent)이 기록을 남긴다. 자동 탈락은 없고 감독 담당자가 확인하는 기록이다.
 * 서버가 꺼져 있던 시간은 유예에 넣지 않는다. 유예는 max(마지막 신호, 이 서버가 켜진 시각) 부터 센다.
 * 이 서버 프로세스가 켜진 시각만 쓰므로 DB 변경이 없고, 두 대가 겹쳐 떠도 새로 켜진 서버가 더 너그러울 뿐 응시자를 부당하게 만료시키지 않는다.
 */
@Component
@RequiredArgsConstructor
public class ConnectionGraceService {
    static final Duration GRACE = Duration.ofMinutes(5);
    /** 이보다 오래 신호가 없다 돌아오면 "끊김"으로 본다 (잠깐의 네트워크 지연·브라우저 타이머 지연은 넘긴다) */
    static final Duration GAP = Duration.ofSeconds(90);

    private final ExamParticipantRepository participants;
    private final ExamSessionRepository sessions;
    private final ProctorEventRepository events;
    private final ParticipantProgressService progress;
    private final Clock clock;
    /** 이 서버가 요청을 받기 시작한 시각. 그 전에는 응시자의 신호를 받을 수 없었으므로 유예에 넣지 않는다 */
    private volatile Instant serverStartedAt;

    @PostConstruct
    void initServerStartedAt() {
        serverStartedAt = clock.instant();
    }

    /** 서버가 준비되면 그 시각부터 유예를 센다. 시작하는 동안(웹 서버가 열리기 전)의 신호 공백도 빼기 위해 준비 완료 시점으로 다시 잡는다 */
    @EventListener(ApplicationReadyEvent.class)
    public void markServerStarted() {
        serverStartedAt = clock.instant();
    }

    public Instant serverStartedAt() {
        return serverStartedAt;
    }

    /** 유예를 세는 기준 시각: 마지막 신호와 서버가 켜진 시각 중 늦은 쪽. 신호가 아직 없으면 null */
    static Instant graceBase(ExamParticipant p, Instant serverStartedAt) {
        Instant last = p.getLastSeenAt();
        if (last == null) return null;
        return last.isBefore(serverStartedAt) ? serverStartedAt : last;
    }

    /** 이 대상자의 링크가 유예를 넘겨 쓸 수 없는 상태인가 (아직 기록되지 않았어도 판단한다) */
    public static boolean isExpired(ExamParticipant p, boolean started, boolean finished, Instant now, Instant serverStartedAt) {
        if (p.getLinkExpiredAt() != null) return true;
        Instant base = graceBase(p, serverStartedAt);
        return started && !finished && base != null && Duration.between(base, now).compareTo(GRACE) > 0;
    }

    /**
     * 시작한 응시자가 다시 연결됐을 때 (재입장, 신호). 호출하는 쪽의 트랜잭션 안에서 부른다.
     * 만료면 기록을 남기고 LinkExpiredException 을 던진다 (호출하는 쪽은 noRollbackFor 로 기록을 지키거나 예외를 잡는다).
     */
    void touch(ExamParticipant p, Instant now) {
        if (p.getLinkExpiredAt() != null) throw new LinkExpiredException();
        Instant last = graceBase(p, serverStartedAt);
        if (last != null) {
            Duration gap = Duration.between(last, now);
            if (gap.compareTo(GRACE) > 0) {
                expire(p, last, now);
                throw new LinkExpiredException();
            }
            if (gap.compareTo(GAP) > 0) {
                events.save(new ProctorEvent(p.getId(), ProctorEvent.Type.CONNECTION_LOST, last, (int) gap.toMillis(), null,
                        "{\"gapSeconds\":" + gap.toSeconds() + "}", now));
            }
        }
        p.markSeen(now);
    }

    private void expire(ExamParticipant p, Instant last, Instant now) {
        p.expireLink(now);
        recordExpired(p, last, now);
    }

    private void recordExpired(ExamParticipant p, Instant last, Instant now) {
        events.save(new ProctorEvent(p.getId(), ProctorEvent.Type.LINK_EXPIRED, last.plus(GRACE), (int) Duration.between(last, now).toMillis(), null,
                "{\"graceMinutes\":" + GRACE.toMinutes() + "}", now));
    }

    /**
     * 담당자(매니저·감독관·관리자)가 만료된 링크를 되살린다. 응시자는 같은 링크로 다시 들어와 종료 시각까지 이어서 풀 수 있다.
     * 종료 시각은 그대로이고, 끊긴 동안 흐른 시간은 돌려주지 않는다. 만료 기록(LINK_EXPIRED)은 두고 복구 기록(LINK_RESTORED)을 따로 남긴다.
     * 진행 중인 시험의 아직 제출하지 않은 응시자만 되살릴 수 있다. 같은 행을 잠가 응시자의 신호·입장과 줄을 선다.
     */
    @Transactional
    public ParticipantResponse restore(Long sessionId, Long participantId, Long restoredBy) {
        Instant now = clock.instant();
        ExamParticipant p = participants.lockById(participantId)
                .filter(x -> x.getSession().getId().equals(sessionId))
                .orElseThrow(ExamParticipantNotFoundException::new);
        requireLive(p.getSession(), now);
        if (p.getLinkExpiredAt() == null) throw new ExamParticipantStateException("만료되지 않은 링크입니다.");
        ParticipantProgressService.Progress pr = progress.of(p);
        if (pr.finished()) throw new ExamParticipantStateException("이미 제출한 응시자입니다.");
        restoreLink(p, now, restoredBy);
        return ParticipantResponse.from(p, pr, now, serverStartedAt);
    }

    /**
     * 진행 중인 회차에서 만료됐고 아직 제출하지 않은 응시자를 한꺼번에 되살린다 (서버 장애 뒤 등). 권한·기록은 한 명 복구와 같다.
     * 사람마다 같은 행 잠금으로 신호·입장과 줄을 서고, LINK_RESTORED 를 하나씩 남긴다. 이미 제출했거나 되살릴 필요가 없는 사람은 건너뛴다.
     */
    @Transactional
    public RestoreAllResponse restoreAllExpired(Long sessionId, Long restoredBy) {
        Instant now = clock.instant();
        ExamSession session = sessions.findById(sessionId).orElseThrow(() -> new ExamSessionNotFoundException("없는 회차입니다."));
        requireLive(session, now);
        int restored = 0;
        for (Long id : participants.findExpiredIdsBySessionId(sessionId)) {
            ExamParticipant p = participants.lockById(id).orElse(null);
            if (p == null || p.getLinkExpiredAt() == null || progress.of(p).finished()) continue;
            restoreLink(p, now, restoredBy);
            restored++;
        }
        return new RestoreAllResponse(restored);
    }

    private static void requireLive(ExamSession session, Instant now) {
        if (session.phase(now) != ExamSession.Phase.LIVE) throw new ExamSessionStateException("진행 중인 시험에서만 링크를 되살릴 수 있습니다.");
    }

    private void restoreLink(ExamParticipant p, Instant now, Long restoredBy) {
        Instant expiredAt = p.getLinkExpiredAt();
        p.restoreLink(now);
        int offlineMs = (int) Math.min(Integer.MAX_VALUE, Duration.between(expiredAt, now).toMillis());
        events.save(new ProctorEvent(p.getId(), ProctorEvent.Type.LINK_RESTORED, now, offlineMs, null,
                "{\"restoredBy\":" + restoredBy + ",\"expiredAt\":\"" + expiredAt + "\"}", now));
    }

    /** 주기 점검: 진행 중인 회차에서 마지막 신호가 유예를 넘긴 응시자를 만료시킨다. 돌아오지 않아도 기록이 남게 한다. @return 만료시킨 인원 */
    @Transactional
    public int expireAbsent() {
        Instant now = clock.instant();
        Instant cutoff = now.minus(GRACE);
        if (!serverStartedAt.isBefore(cutoff)) return 0; // 켜진 지 5분이 안 됐다: 꺼져 있던 시간은 유예에 넣지 않는다
        List<ExamParticipant> late = participants.findAbsentSince(cutoff, now);
        int n = 0;
        for (ExamParticipant p : late) {
            if (progress.of(p).finished()) continue; // 이미 다 제출한 응시자는 대상이 아니다
            if (participants.expireIfAbsent(p.getId(), cutoff, now) == 0) continue; // 그 사이 신호가 와서 만료시키지 않는다
            recordExpired(p, graceBase(p, serverStartedAt), now);
            n++;
        }
        return n;
    }
}
