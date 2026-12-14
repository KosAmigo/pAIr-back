package com.pair.domain.attempt.repository;

import com.pair.domain.attempt.entity.Attempt;
import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AttemptRepository extends JpaRepository<Attempt, Long> {

    List<Attempt> findByUserIdAndModeOrderByStartedAtDesc(Long userId, Attempt.Mode mode);

    /** 이 회원의 응시를 모두 지운 것으로 표시한다(이미 지운 것은 그대로). 탈퇴 기록 파기가 쓴다. 바뀐 행 수 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Attempt a set a.deletedAt = :at where a.userId = :userId and a.deletedAt is null")
    int hideAllOfUser(@Param("userId") Long userId, @Param("at") java.time.Instant at);

    /** 이 회원의 응시 ID */
    @Query("select a.id from Attempt a where a.userId = :userId")
    List<Long> findIdsByUserId(@Param("userId") Long userId);

    /** 이 대상자의 실전 응시 ID */
    @Query("select a.id from Attempt a where a.participantId = :participantId")
    List<Long> findIdsByParticipantId(@Param("participantId") Long participantId);

    /** 제출하지 않은 응시만 지운 것으로 표시한다. 바뀐 행 수(0이면 이미 지웠거나 제출을 마친 응시) */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Attempt a set a.deletedAt = :at
            where a.id = :id and a.deletedAt is null
              and a.status in (com.pair.domain.attempt.dto.AttemptStateDto.Status.SOLVING, com.pair.domain.attempt.dto.AttemptStateDto.Status.FOLLOWUP)
            """)
    int softDelete(@Param("id") Long id, @Param("at") java.time.Instant at);

    List<Attempt> findByParticipantIdOrderByIdAsc(Long participantId);

    /** 상태별 응시 수 (모니터링: 채점 대기 건수) */
    long countByStatus(com.pair.domain.attempt.dto.AttemptStateDto.Status status);

    /** 회차의 응시 수 (대상자 × 과제) */
    @Query("select count(a) from Attempt a, com.pair.domain.exam.entity.ExamParticipant p where a.participantId = p.id and p.session.id = :sessionId")
    long countBySession(@Param("sessionId") Long sessionId);

    /** 회차의 후속 질문 생성 비용: 모델별 호출 수(모델을 부른 응시 수)와 토큰 합계 */
    @Query("""
            select a.followupGenModel as model, count(a) as calls, coalesce(sum(a.followupGenInputTokens), 0) as inputTokens,
                   coalesce(sum(a.followupGenOutputTokens), 0) as outputTokens
            from Attempt a, com.pair.domain.exam.entity.ExamParticipant p
            where a.participantId = p.id and p.session.id = :sessionId and a.followupGenModel is not null
            group by a.followupGenModel
            """)
    List<FollowUpUsage> followUpUsageBySession(@Param("sessionId") Long sessionId);

    @SuppressWarnings("unused")
    interface FollowUpUsage {
        String getModel();
        long getCalls();
        long getInputTokens();
        long getOutputTokens();
    }

    /** 상태별 응시 ID (서버 시작 때 채점이 끊긴 응시 찾기) */
    @Query("select a.id from Attempt a where a.status = :status order by a.id")
    List<Long> findIdsByStatus(@Param("status") com.pair.domain.attempt.dto.AttemptStateDto.Status status);

    /** 이 상태이고, 후속 질문을 before 전에 마친(또는 시각이 없는) 응시 id. 채점 복구가 맡은 곳 없는 채점을 찾을 때 쓴다 */
    @Query("select a.id from Attempt a where a.status = :status and (a.followupsDoneAt is null or a.followupsDoneAt < :before)")
    List<Long> findIdsByStatusSettledBefore(@Param("status") com.pair.domain.attempt.dto.AttemptStateDto.Status status,
            @Param("before") java.time.Instant before);

    /** 채점을 맡기 전에 응시 행을 잠근다(같은 응시를 두 서버가 동시에 맡지 않게). 트랜잭션 안에서만 쓴다 */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Attempt a where a.id = :id")
    java.util.Optional<Attempt> findForScoring(@Param("id") Long id);

    /** 후속 질문을 채우기 전에 응시 행을 잠근다(만드는 쪽과 시간 초과로 대체하는 쪽 중 먼저 온 하나만 채우게). 트랜잭션 안에서만 쓴다 */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Attempt a where a.id = :id")
    java.util.Optional<Attempt> findForFollowUps(@Param("id") Long id);

    /** 여러 대상자의 응시를 한 번에 (목록 화면에서 대상자마다 따로 읽지 않도록) */
    List<Attempt> findByParticipantIdIn(Collection<Long> participantIds);

    boolean existsByParticipantId(Long participantId);

    /** 이 체크포인트들에서 갈라진 응시 (복기 트리의 자식) */
    List<Attempt> findByForkedFromCheckpointIdIn(Collection<Long> checkpointIds);

    /** 후속 질문까지 마친 응시 ID (최근 순) */
    @Query("select a.id from Attempt a where a.followupsDoneAt is not null order by a.id desc")
    List<Long> findFinishedIds();

    /**
     * 다시 채점 시작: 지금 상태가 expected 일 때만 SCORING 으로 바꾼다. 바뀐 행 수(0이면 다른 요청이 먼저 바꿨다)
     * 상태 검사와 변경을 DB 에서 한 번에 해서 동시에 눌러도 하나만 성공한다.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Attempt a set a.status = com.pair.domain.attempt.dto.AttemptStateDto.Status.SCORING, a.error = null
            where a.id = :id and a.status = :expected and a.followupsDoneAt is not null
            """)
    int startRescoring(@Param("id") Long id, @Param("expected") com.pair.domain.attempt.dto.AttemptStateDto.Status expected);

    /**
     * 후속 질문 마무리: 지금 상태가 FOLLOWUP 일 때만 SCORING 으로 바꾸고 완료 시각을 적는다. 바뀐 행 수(0이면 다른 요청이 먼저 바꿨다).
     * 응시자가 두 번 누르거나 응시자 제출과 시험 종료 자동 마무리가 겹쳐도 하나만 채점을 시작한다.
     */
    @org.springframework.transaction.annotation.Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Attempt a set a.status = com.pair.domain.attempt.dto.AttemptStateDto.Status.SCORING, a.followupsDoneAt = :at
            where a.id = :id and a.status = com.pair.domain.attempt.dto.AttemptStateDto.Status.FOLLOWUP and a.deletedAt is null
            """)
    int startScoring(@Param("id") Long id, @Param("at") java.time.Instant at);

    /**
     * 제출을 차지한다: 풀이 중인 응시만 FOLLOWUP 으로 바꾸고 제출 시각을 적는다. 바뀐 행 수(0이면 다른 요청이 먼저 제출했다).
     * 응시자가 두 번 누르거나 직접 제출과 시험 종료 자동 제출이 겹쳐도 하나만 통과한다.
     */
    @org.springframework.transaction.annotation.Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Attempt a set a.status = com.pair.domain.attempt.dto.AttemptStateDto.Status.FOLLOWUP,a.submittedAt = :at
            where a.id = :id and a.status = com.pair.domain.attempt.dto.AttemptStateDto.Status.SOLVING
            """)
    int submit(@Param("id") Long id, @Param("at") java.time.Instant at);

    /** 첫 유효 시각만 적는다(이미 있으면 그대로). 먼저 읽어 둔 응시 전체를 저장하다 상태를 되돌리지 않게 이 한 칸만 바꾼다. 바뀐 행 수 */
    @org.springframework.transaction.annotation.Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Attempt a set a.firstValidAt = :at where a.id = :id and a.firstValidAt is null")
    int markFirstValid(@Param("id") Long id, @Param("at") java.time.Instant at);

    /** 풀이 시간 기록: 쌓인 시간과 마지막 신호 시각만 바꾼다. 제출한 응시에는 쓰지 않는다. 바뀐 행 수 */
    @org.springframework.transaction.annotation.Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Attempt a set a.activeSeconds = :seconds, a.activeAt = :at where a.id = :id and a.submittedAt is null")
    int updateActive(@Param("id") Long id, @Param("seconds") long seconds, @Param("at") java.time.Instant at);

    /** 회차별 제출 완료 인원: 응시가 있고, 제출 안 한 응시가 하나도 없는 대상자 수 */
    interface SessionSubmitted {
        Long getSessionId();
        long getSubmitted();
    }

    @Query("""
            select p.session.id as sessionId, count(p) as submitted
            from com.pair.domain.exam.entity.ExamParticipant p
            where p.session.id in :sessionIds
              and exists (select 1 from Attempt a where a.participantId = p.id)
              and not exists (select 1 from Attempt a where a.participantId = p.id and a.submittedAt is null)
            group by p.session.id
            """)
    List<SessionSubmitted> countSubmittedBySessionIds(@Param("sessionIds") Collection<Long> sessionIds);

    /** 관리자 통계: 응시 모드별 시작·제출 수 */
    @SuppressWarnings("unused") // 스프링 데이터가 구현하는 조회 결과 인터페이스
    interface ModeCount {
        com.pair.domain.attempt.entity.Attempt.Mode getMode();
        long getStarted();
        long getSubmitted();
    }

    /** 기간 안에 시작한 응시를 모드별로 센다. 지운 응시와 관리자가 시험 삼아 푼 응시는 뺀다 */
    @org.springframework.data.jpa.repository.Query("""
            select a.mode as mode, count(a) as started, count(a.submittedAt) as submitted from Attempt a
            where a.deletedAt is null and a.startedAt >= :from and a.startedAt < :to
              and (a.userId is null or a.userId not in (select u.id from com.pair.domain.auth.entity.AuthAccount u where u.role = com.pair.global.security.CurrentUser.Role.ADMIN))
            group by a.mode
            """)
    java.util.List<ModeCount> countByModeBetween(@org.springframework.data.repository.query.Param("from") java.time.Instant from, @org.springframework.data.repository.query.Param("to") java.time.Instant to);

    /** 관리자 회원 목록: 회원별 자가진단 응시 요약 */
    interface UserAttemptSummary {
        Long getUserId();
        long getStarted();
        long getSubmitted();
        java.time.Instant getLastStartedAt();
    }

    @org.springframework.data.jpa.repository.Query("""
            select a.userId as userId, count(a) as started, count(a.submittedAt) as submitted, max(a.startedAt) as lastStartedAt
            from Attempt a
            where a.userId in :userIds and a.deletedAt is null and a.mode = com.pair.domain.attempt.entity.Attempt.Mode.SELF
            group by a.userId
            """)
    java.util.List<UserAttemptSummary> summarizeSelfByUsers(@org.springframework.data.repository.query.Param("userIds") java.util.Collection<Long> userIds);

    /**
     * MMR 첫 응시 판정: 그 사용자가 그 과제를 처음 시작한 자가진단 응시(복기 분기 제외, 지운 응시 포함).
     * 언어판 묶음(base_task_id)은 한 과제로 본다. 시작 시각이 같으면 응시 ID 순. 결과는 하나만 쓴다.
     */
    @Query("""
            select a.id from Attempt a
            where a.userId = :userId and a.mode = com.pair.domain.attempt.entity.Attempt.Mode.SELF
              and a.taskId in (select t.id from com.pair.domain.task.entity.Task t, com.pair.domain.task.entity.Task asked
                               where asked.id = :taskId and coalesce(t.baseTaskId, t.id) = coalesce(asked.baseTaskId, asked.id))
              and a.forkedFromCheckpointId is null
            order by a.startedAt asc, a.id asc
            """)
    List<Long> findSelfAttemptIdsInStartOrder(@Param("userId") Long userId, @Param("taskId") Long taskId,
                                              org.springframework.data.domain.Pageable page);

    /** MMR 다시 채우기: 복기 분기를 뺀 자가진단 응시 전부(시작 순). 사용자·과제마다 첫 것만 쓴다. taskId 는 언어판이면 기준 과제 */
    interface SelfStart {
        Long getId();
        Long getUserId();
        Long getTaskId();
    }

    @Query("""
            select a.id as id, a.userId as userId, coalesce(t.baseTaskId, t.id) as taskId
            from Attempt a, com.pair.domain.task.entity.Task t
            where t.id = a.taskId and a.mode = com.pair.domain.attempt.entity.Attempt.Mode.SELF and a.forkedFromCheckpointId is null and a.userId is not null
            order by a.startedAt asc, a.id asc
            """)
    List<SelfStart> findSelfStartsInOrder();
}
