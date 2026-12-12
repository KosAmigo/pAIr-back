package com.pair.domain.exam.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import com.pair.domain.exam.exception.InviteLinkInvalidException;
import java.util.Optional;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.global.security.InviteTokenService;

import jakarta.persistence.LockModeType;

public interface ExamParticipantRepository extends JpaRepository<ExamParticipant, Long> {

    /** 대상자가 속한 회차의 종료 시각 */
    @Query("select s.endsAt from ExamParticipant p join p.session s where p.id = :participantId")
    Optional<Instant> findSessionEndsAt(@Param("participantId") Long participantId);

    /**
     * 개인정보를 아직 파기하지 않았고, 회차가 끝난(취소했으면 취소한) 지 cutoff 이전인 대상자. 오래된 회차부터.
     */
    @Query("""
            select p from ExamParticipant p join p.session s
            where p.purgedAt is null
              and ((s.canceledAt is not null and s.canceledAt <= :cutoff) or (s.canceledAt is null and s.endsAt <= :cutoff))
            order by s.endsAt, p.id
            """)
    List<ExamParticipant> findDueForPurge(@Param("cutoff") Instant cutoff, org.springframework.data.domain.Pageable page);

    /** 회차별 인원 집계 한 줄 (목록 화면에서 회차마다 따로 세지 않도록 한 번에 묶는다) */
    interface SessionCounts {
        Long getSessionId();
        long getTotal();
        long getEntered();
    }

    /**
     * 추론 서버를 쓰는 중인 응시자 수: 서버 추론 감독 회차(진행 중·미취소·미종료)에 입장했고 링크가 아직 만료되지 않은 대상자.
     * 일찍 제출한 응시자도 회차가 끝날 때까지 세므로 "있는 쪽"으로 틀린다 (끄기 경고·자동 끄기가 더 보수적).
     */
    @Query("""
            select count(p) from ExamParticipant p join p.session s
            where s.serverVision = true and s.proctoring = true and s.canceledAt is null and s.closedAt is null
              and s.endsAt > :now and p.enteredAt is not null and p.linkExpiredAt is null
            """)
    long countServerVisionActive(@Param("now") Instant now);

    @Query("select s.scoringMode from ExamParticipant p join p.session s where p.id = :participantId")
    Optional<com.pair.domain.exam.entity.ExamSession.ScoringMode> findScoringModeByParticipantId(@Param("participantId") Long participantId);

    @EntityGraph(attributePaths = "session")
    Optional<ExamParticipant> findByInviteTokenHash(String inviteTokenHash);

    /** 입장 링크 토큰으로 대상자를 찾는다. 형식이 틀렸거나 없는 링크면 InviteLinkInvalidException */
    default ExamParticipant requireByInviteToken(String token) {
        if (!InviteTokenService.looksValid(token)) throw new InviteLinkInvalidException();
        return findByInviteTokenHash(InviteTokenService.hash(token))
                .orElseThrow(InviteLinkInvalidException::new);
    }

    /** 추론 서버가 보낸 이벤트·판정의 sessionKey(= vision_key)로 응시자를 찾는다 */
    @EntityGraph(attributePaths = "session")
    Optional<ExamParticipant> findByVisionKey(String visionKey);

    /** 시작·제출처럼 두 번 눌리면 안 되는 요청용. 같은 대상자의 요청은 줄을 세운다 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from ExamParticipant p join fetch p.session where p.inviteTokenHash = :hash")
    Optional<ExamParticipant> lockByInviteTokenHash(@Param("hash") String hash);

    /** 콘솔에서 링크를 되살릴 때용. 응시자의 입장·신호 요청(위 메서드)과 같은 행을 잠가 서로 줄을 선다 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from ExamParticipant p join fetch p.session where p.id = :id")
    Optional<ExamParticipant> lockById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from ExamParticipant p where p.session.id = :sessionId order by p.id")
    List<ExamParticipant> lockBySessionId(@Param("sessionId") Long sessionId);

    @EntityGraph(attributePaths = "session")
    List<ExamParticipant> findBySessionIdOrderByIdAsc(Long sessionId);

    long countBySessionId(Long sessionId);

    /**
     * 회차 과제를 모두 제출하지 않은 대상자 수(응시가 없거나, 과제 수보다 적게 시작했거나, 제출하지 않은 응시가 있음).
     * "모두 제출했는가"만 알면 되는 주기 점검이 응시와 과제를 통째로 읽지 않게 DB 에서 센다.
     */
    @Query("""
            select count(p) from ExamParticipant p
            where p.session.id = :sessionId
              and (not exists (select 1 from Attempt a where a.participantId = p.id)
                   or exists (select 1 from Attempt a where a.participantId = p.id and a.submittedAt is null)
                   or (select count(a) from Attempt a where a.participantId = p.id) < size(p.session.tasks))
            """)
    long countNotFinishedBySessionId(@Param("sessionId") Long sessionId);

    /** 연결 유예 점검: 진행 중인 회차에서 마지막 신호가 cutoff 보다 오래됐고 아직 링크가 만료되지 않은 대상자 */
    @Query("""
            select p from ExamParticipant p join fetch p.session s
            where p.lastSeenAt is not null and p.lastSeenAt < :cutoff and p.linkExpiredAt is null
              and s.canceledAt is null and s.startsAt <= :now and s.endsAt > :now
            """)
    List<ExamParticipant> findAbsentSince(@Param("cutoff") Instant cutoff, @Param("now") Instant now);

    /**
     * 주기 점검의 만료: 읽은 뒤에도 마지막 신호가 cutoff 보다 오래됐고 아직 만료 전일 때만 만료 시각을 적는다. 바뀐 행 수(0이면 그 사이 신호가 왔다).
     * 엔티티를 저장하면 읽은 때의 last_seen_at 으로 그 사이 들어온 신호를 덮어쓴다.
     */
    @org.springframework.transaction.annotation.Transactional
    @Modifying
    @Query("update ExamParticipant p set p.linkExpiredAt = :at where p.id = :id and p.linkExpiredAt is null and p.lastSeenAt < :cutoff")
    int expireIfAbsent(@Param("id") Long id, @Param("cutoff") Instant cutoff, @Param("at") Instant at);

    /** 일괄 복구 대상 후보: 링크가 만료된 대상자 */
    @Query("select p.id from ExamParticipant p where p.session.id = :sessionId and p.linkExpiredAt is not null order by p.id")
    List<Long> findExpiredIdsBySessionId(@Param("sessionId") Long sessionId);

    @Query("select p.id from ExamParticipant p where p.session.id = :sessionId order by p.id")
    List<Long> findIdsBySessionId(@Param("sessionId") Long sessionId);

    /**
     * 하루 전 알림 대상: 시작이 (now, until] 사이이고 아직 알림을 안 보냈으며, 초대 메일을 시작 24시간보다 전에 받은 사람.
     * 시작 24시간 안에 등록된 사람은 초대 메일이 곧 알림이라 다시 보내지 않는다.
     * 시작 시각이 회차마다 달라 "시작 - 24시간" 비교는 서비스에서 한 번 더 한다.
     */
    @Query("""
            select p from ExamParticipant p join fetch p.session s
            where s.canceledAt is null and s.startsAt > :now and s.startsAt <= :until
              and p.remindedAt is null and p.inviteStatus = com.pair.domain.exam.entity.ExamParticipant.InviteStatus.SENT
              and p.id > :afterId
            order by p.id
            """)
    List<ExamParticipant> findReminderCandidates(@Param("now") Instant now, @Param("until") Instant until,
            @Param("afterId") long afterId, org.springframework.data.domain.Pageable page);

    /**
     * 초대 메일 결과 기록. 엔티티를 다시 저장하면 그 사이 응시자가 입장·시작한 기록을 덮어쓰므로 이 두 컬럼만 바꾼다.
     * 토큰이 그 사이 다시 발급됐으면(해시가 다르면) 옛 메일 결과는 버린다.
     */
    @Modifying
    @Query("""
            update ExamParticipant p set p.inviteStatus = :status, p.inviteError = :error
            where p.id = :id and p.inviteTokenHash = :hash
            """)
    void recordInviteResult(@Param("id") Long id, @Param("hash") String hash,
            @Param("status") ExamParticipant.InviteStatus status, @Param("error") String error);

    /** 알림 발송 자리 잡기. 같은 이유로 reminded_at 만 바꾼다 */
    @Modifying
    @Query("update ExamParticipant p set p.remindedAt = :at where p.id in :ids and p.remindedAt is null")
    void markReminded(@Param("ids") Collection<Long> ids, @Param("at") Instant at);

    @Query("select p.email from ExamParticipant p where p.session.id = :sessionId and lower(p.email) in :emails")
    List<String> findExistingEmails(@Param("sessionId") Long sessionId, @Param("emails") Collection<String> emails);

    @Query("""
            select p.session.id as sessionId, count(p) as total, count(p.enteredAt) as entered
            from ExamParticipant p where p.session.id in :sessionIds group by p.session.id
            """)
    List<SessionCounts> countBySessionIds(@Param("sessionIds") Collection<Long> sessionIds);

    /** 관리자 통계: 기간 안에 시작하는(취소하지 않은) 회차의 대상자 수 */
    @org.springframework.data.jpa.repository.Query("select count(p) from ExamParticipant p where p.session.canceledAt is null and p.session.startsAt >= :from and p.session.startsAt < :to")
    long countInSessionsStartingBetween(@org.springframework.data.repository.query.Param("from") java.time.Instant from, @org.springframework.data.repository.query.Param("to") java.time.Instant to);
}
