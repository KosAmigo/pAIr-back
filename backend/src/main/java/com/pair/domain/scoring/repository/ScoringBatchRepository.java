package com.pair.domain.scoring.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.pair.domain.scoring.entity.ScoringBatch;

public interface ScoringBatchRepository extends JpaRepository<ScoringBatch, Long> {

    boolean existsByAttemptIdAndStatus(Long attemptId, String status);

    /** 이 응시들 가운데 열린(WAITING) 배치 작업이 있는 응시. 채점 복구가 배치 채점 중인 응시를 건드리지 않게 쓴다 */
    @Query("select b.attemptId from ScoringBatch b where b.status = 'WAITING' and b.attemptId in :ids")
    List<Long> findOpenAttemptIds(@Param("ids") java.util.Collection<Long> ids);

    @Query("select b.id from ScoringBatch b where b.status = 'WAITING' order by b.id")
    List<Long> openIds();

    /**
     * 열린 작업 하나를 잠그고 가져온다. 다른 서버가 이미 잡은 행은 건너뛴다(없으면 빈 값).
     * 트랜잭션 안에서만 쓴다: 잠금은 트랜잭션이 끝날 때까지 유지된다.
     */
    @Query(value = "select * from scoring_batches where batch_job_id = :id and status = 'WAITING' for update skip locked", nativeQuery = true)
    Optional<ScoringBatch> lockOpen(@Param("id") Long id);
}
