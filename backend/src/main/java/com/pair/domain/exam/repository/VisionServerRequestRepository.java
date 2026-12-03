package com.pair.domain.exam.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.pair.domain.exam.entity.VisionServerRequest;

public interface VisionServerRequestRepository extends JpaRepository<VisionServerRequest, Long> {

    boolean existsBySessionId(Long sessionId);

    boolean existsByHandledAtIsNull();

    Optional<VisionServerRequest> findBySessionId(Long sessionId);

    /** 회차 저장과 같은 트랜잭션에서 부르므로 영속성 컨텍스트를 비우지 않는다 (비우면 회차가 떨어져 나간다) */
    @Modifying(flushAutomatically = true)
    @Query("delete from VisionServerRequest r where r.sessionId = :sessionId")
    void deleteBySessionId(@Param("sessionId") Long sessionId);

    /** 서버가 준비됨이 되었을 때: 대기 중인 요청을 모두 처리됨으로 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update VisionServerRequest r set r.handledAt = :now where r.handledAt is null")
    int markAllHandled(@Param("now") Instant now);

    /** 처리됨인데 아직 알림을 안 보낸 요청의 회차 id (종료 안 된 것만 목록에 남아 있다) */
    @Query("select r.sessionId from VisionServerRequest r where r.handledAt is not null and r.notifiedAt is null order by r.id")
    List<Long> findUnnotifiedHandledSessionIds();

    boolean existsByHandledAtIsNotNullAndNotifiedAtIsNull();

    /** 아직 안 보낸 요청만 보낸 것으로 선점한다 (동시에 두 번 보내지 않게). 1이면 선점 성공 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update VisionServerRequest r set r.notifiedAt = :now where r.sessionId = :sessionId and r.notifiedAt is null")
    int claimNotice(@Param("sessionId") Long sessionId, @Param("now") Instant now);

    /** 선점했던 알림이 실패했을 때 되돌린다 (선점한 시각과 같을 때만) */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update VisionServerRequest r set r.notifiedAt = null where r.sessionId = :sessionId and r.notifiedAt = :claimedAt")
    int releaseNotice(@Param("sessionId") Long sessionId, @Param("claimedAt") Instant claimedAt);

    /** 다시 알리기 성공: 시각을 새로 기록 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update VisionServerRequest r set r.notifiedAt = :now where r.sessionId = :sessionId")
    int setNotified(@Param("sessionId") Long sessionId, @Param("now") Instant now);

    /** 시험 종료 시각이 지난 회차의 요청 제거 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from VisionServerRequest r where r.sessionId in (select s.id from ExamSession s where s.endsAt <= :now)")
    void deleteEnded(@Param("now") Instant now);

    /** 관리자 목록: 아직 유효한(감독 유지, 취소 안 함, 종료 전) 회차의 요청. 시험 시작이 빠른 순 */
    @Query("""
            select s.id as sessionId, s.companyId as companyId, s.title as title, s.startsAt as startsAt,
                   r.createdAt as requestedAt, r.handledAt as handledAt, r.notifiedAt as notifiedAt
            from VisionServerRequest r, ExamSession s
            where s.id = r.sessionId and s.serverVision = true and s.canceledAt is null and s.endsAt > :now
            order by s.startsAt asc, r.id asc
            """)
    List<Row> findActive(@Param("now") Instant now);

    interface Row {
        Long getSessionId();
        Long getCompanyId();
        String getTitle();
        Instant getStartsAt();
        Instant getRequestedAt();
        Instant getHandledAt();
        Instant getNotifiedAt();
    }
}
