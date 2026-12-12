package com.pair.domain.exam.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.pair.domain.exam.entity.ExamSession;

public interface ExamSessionRepository extends JpaRepository<ExamSession, Long> {

    @EntityGraph(attributePaths = "tasks")
    List<ExamSession> findByCompanyIdOrderByStartsAtDesc(Long companyId);

    /** 관리자용 전체 목록 */
    @EntityGraph(attributePaths = "tasks")
    List<ExamSession> findAllByOrderByStartsAtDesc();

    /** 권한 확인용: 회차의 회사만 (엔티티를 다 읽지 않는다) */
    @Query("select s.companyId from ExamSession s where s.id = :id")
    Optional<Long> findCompanyIdById(@Param("id") Long id);

    /** 대상자 원본 파일이 남아 있고, 끝난(취소한) 지 cutoff 이전이며, 대상자 개인정보를 모두 파기한 회차 */
    @Query("""
            select s from ExamSession s
            where s.participantsCsvKey is not null
              and ((s.canceledAt is not null and s.canceledAt <= :cutoff) or (s.canceledAt is null and s.endsAt <= :cutoff))
              and not exists (select 1 from ExamParticipant p where p.session = s and p.purgedAt is null)
            order by s.endsAt
            """)
    List<ExamSession> findCsvDueForPurge(@Param("cutoff") Instant cutoff, org.springframework.data.domain.Pageable page);

    /** 과제 노출 집계: 취소하지 않은 회차에 걸린 (과제, 회사) 쌍과 그 회사가 마지막으로 회차를 만든 시각. 회차 내용은 읽지 않는다 */
    @Query("select t.taskId as taskId, s.companyId as companyId, max(s.createdAt) as lastUsedAt from ExamSession s join s.tasks t "
            + "where s.canceledAt is null group by t.taskId, s.companyId")
    List<TaskCompany> findTaskCompanies();

    interface TaskCompany {
        Long getTaskId();

        Long getCompanyId();

        Instant getLastUsedAt();
    }

    boolean existsByCompanyIdAndCanceledAtIsNullAndEndsAtAfter(Long companyId, Instant now);

    /** 종료 시각이 지났는데 아직 자동 제출 처리가 안 된 회차 (취소한 회차는 닫을 것이 없다) */
    List<ExamSession> findByEndsAtLessThanEqualAndClosedAtIsNullAndCanceledAtIsNull(Instant now);

    /**
     * 전원 제출로 종료 시각 전에 닫혔지만(closedAt &lt; endsAt) 종료 시각이 지난 뒤에도 후속 질문 단계에 머문 응시가 남은 회차(since 이후에 끝난 것만).
     * 이 응시는 시간이 끝나 응시자가 직접 마칠 수 없으니 자동 제출이 빈 답으로 마무리해 채점으로 넘겨야 한다.
     */
    @Query("""
            select s from ExamSession s
            where s.canceledAt is null and s.closedAt is not null and s.closedAt < s.endsAt and s.endsAt <= :cutoff and s.endsAt > :since
              and exists (select 1 from Attempt a, ExamParticipant p
                          where a.participantId = p.id and p.session = s
                            and a.status in (com.pair.domain.attempt.dto.AttemptStateDto.Status.SOLVING,
                                             com.pair.domain.attempt.dto.AttemptStateDto.Status.FOLLOWUP))
            """)
    List<ExamSession> findClosedEarlyWithUnfinishedAttempts(@Param("cutoff") Instant cutoff, @Param("since") Instant since);

    /** 아직 진행 중이고 응시자가 모두 제출하면 즉시 닫을 회차 */
    List<ExamSession> findByStartsAtLessThanEqualAndEndsAtAfterAndClosedAtIsNullAndCanceledAtIsNull(Instant now, Instant after);

    /** 배포 금지 확인: 시작했고 아직 닫히지 않은(취소하지 않은) 회차 수. 종료 시각이 막 지나 자동 제출을 기다리는 회차도 센다 */
    @Query("select count(s) from ExamSession s where s.canceledAt is null and s.startsAt <= :now and s.closedAt is null")
    long countInProgress(@Param("now") Instant now);

    /** 위 가운데 서버 추론 감독 회차 */
    @Query("select count(s) from ExamSession s where s.canceledAt is null and s.startsAt <= :now and s.closedAt is null and s.serverVision = true")
    long countInProgressServerVision(@Param("now") Instant now);

    /** 관리자 통계: 기간 안에 시작하는(취소하지 않은) 회차 수 */
    @org.springframework.data.jpa.repository.Query("select count(s) from ExamSession s where s.canceledAt is null and s.startsAt >= :from and s.startsAt < :to")
    long countStartingBetween(@org.springframework.data.repository.query.Param("from") java.time.Instant from, @org.springframework.data.repository.query.Param("to") java.time.Instant to);
}
