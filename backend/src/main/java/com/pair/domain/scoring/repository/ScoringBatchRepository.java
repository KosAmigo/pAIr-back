package com.pair.domain.scoring.repository;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.scoring.entity.ScoringBatch;

public interface ScoringBatchRepository extends JpaRepository<ScoringBatch, Long> {

    boolean existsByAttemptIdAndStatus(Long attemptId, String status);

    /** 이 응시들 가운데 열린(WAITING) 배치 작업이 있는 응시. 채점 복구가 배치 채점 중인 응시를 건드리지 않게 쓴다 */
    @Query("select b.attemptId from ScoringBatch b where b.status = 'WAITING' and b.attemptId in :ids")
    List<Long> findOpenAttemptIds(@Param("ids") java.util.Collection<Long> ids);

    @Query("select b.id from ScoringBatch b where b.status = 'WAITING' order by b.id")
    List<Long> openIds();

    /** 다른 서버가 이미 잡은 행은 건너뛴다(없으면 빈 값). 짧은 상태 확인용: 외부 호출을 하는 동안 쥐지 않는다. 처리 권한은 claim 으로 잡는다 */
    @Query(value = "select * from scoring_batches where batch_job_id = :id and status = 'WAITING' for update skip locked", nativeQuery = true)
    java.util.Optional<ScoringBatch> lockOpen(@Param("id") Long id);

    /** 열린 작업 전부(보낸 배치를 몇 작업이 같이 쓰는지 세는 데 쓴다) */
    @Query("select b from ScoringBatch b where b.status = 'WAITING' order by b.id")
    List<ScoringBatch> open();

    /** 임대가 비었거나 지난 열린 작업 중 대기열에 요청이 있는 것(오래된 순) */
    @Query("select b from ScoringBatch b where b.status = 'WAITING' and b.outbox is not null and (b.leaseUntil is null or b.leaseUntil < :now) order by b.outboxAt, b.id")
    List<ScoringBatch> queued(@Param("now") Instant now);

    /**
     * 작업을 잡는다(임대). 조건부 UPDATE 한 번이라 행 잠금을 길게 쥐지 않고, 두 서버가 동시에 불러도 하나만 1을 받는다.
     * 외부 호출은 이 뒤에 트랜잭션 밖에서 한다. 서버가 죽어도 until 이 지나면 다른 서버가 이어받는다
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update ScoringBatch b set b.leaseUntil = :until, b.version = b.version + 1 where b.id = :id and b.status = 'WAITING' and (b.leaseUntil is null or b.leaseUntil < :now)")
    int claim(@Param("id") Long id, @Param("now") Instant now, @Param("until") Instant until);

    /** 이 번호(임대를 잡았을 때 읽은 version)가 아직 최신인가. 1이면 내가 주인이다 */
    @Query("select count(b) from ScoringBatch b where b.id = :id and b.version = :version")
    long owned(@Param("id") Long id, @Param("version") long version);

    /** 처리를 마치지 못하고 돌려놓는다(상태는 그대로) */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update ScoringBatch b set b.leaseUntil = null where b.id = :id")
    int release(@Param("id") Long id);
}
