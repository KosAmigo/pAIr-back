package com.pair.domain.scoring.repository;

import com.pair.domain.scoring.entity.Scoring;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface ScoringRepository extends JpaRepository<Scoring, Long> {
    Optional<Scoring> findFirstByAttemptIdAndStatusOrderByIdDesc(Long attemptId, String status);

    /** 이 시각 뒤에 시작한 채점 수 (다시 채점 횟수 제한) */
    long countByAttemptIdAndStartedAtAfter(Long attemptId, java.time.Instant after);

    List<Scoring> findByAttemptIdInAndStatus(Collection<Long> attemptIds, String status);

    List<Scoring> findByAttemptIdAndStatus(Long attemptId, String status);

    /** 이 서버가 하는 채점(RUNNING)의 생존 신호를 갱신한다. 갱신한 행 수 */
    @Transactional
    @Modifying
    @Query("update Scoring s set s.heartbeatAt = :now where s.workerId = :worker and s.status = 'RUNNING'")
    int heartbeat(@Param("worker") String worker, @Param("now") java.time.Instant now);

    /**
     * 채점을 DONE 으로 확정한다. 아직 RUNNING 일 때만(조건부 UPDATE) 바꿔서, 끊김 처리(ERROR)된 채점이 뒤늦게 끝나
     * 결과를 덮어쓰지 못하게 한다. 바뀐 행 수(0 이면 이 채점은 더 이상 내 것이 아니다)
     */
    @Modifying
    @Query("update Scoring s set s.status = 'DONE', s.finishedAt = :now where s.id = :id and s.status = 'RUNNING'")
    int markDone(@Param("id") Long id, @Param("now") java.time.Instant now);

    /**
     * 생존 신호가 limit 전에 끊긴 채점(RUNNING). V45 전 기록은 시작 시각으로 본다.
     * 실전 시험 배치 채점(scoring_batches 가 WAITING)의 채점 행은 뺀다: 배치 결과를 최대 wait-minutes 동안 기다리며
     * 생존 신호를 남기지 않고, 상태가 DB 에 있어 ScoringBatchService 가 어느 서버에서든 이어 간다.
     */
    @Query("select s from Scoring s where s.status = 'RUNNING' and coalesce(s.heartbeatAt, s.startedAt) < :limit "
            + "and not exists (select b.id from ScoringBatch b where b.scoringId = s.id and b.status = 'WAITING')")
    List<Scoring> findStaleRunning(@Param("limit") java.time.Instant limit);

    /**
     * 끊긴 채점을 ERROR 로 닫는다. 아직 RUNNING 이고 여전히 끊겨 있을 때만(조건부 UPDATE) 바꿔서,
     * 서버 두 곳이 같이 복구해도 한 곳만 1 을 받는다. 바뀐 행 수
     */
    @Transactional
    @Modifying
    @Query("update Scoring s set s.status = 'ERROR', s.error = :error, s.finishedAt = :now "
            + "where s.id = :id and s.status = 'RUNNING' and coalesce(s.heartbeatAt, s.startedAt) < :limit "
            + "and not exists (select b.id from ScoringBatch b where b.scoringId = s.id and b.status = 'WAITING')")
    int closeStale(@Param("id") Long id, @Param("limit") java.time.Instant limit, @Param("error") String error,
            @Param("now") java.time.Instant now);

    /** 이 응시들 가운데 since 뒤에 채점을 시작한 응시 */
    @Query("select distinct s.attemptId from Scoring s where s.attemptId in :ids and s.startedAt >= :since")
    List<Long> findAttemptIdsStartedSince(@Param("ids") Collection<Long> ids, @Param("since") java.time.Instant since);
}
