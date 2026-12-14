package com.pair.domain.taskgen.repository;

import com.pair.domain.taskgen.entity.TaskGenJob;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * 상태를 바꾸는 쿼리는 모두 조건부 UPDATE 다(SKIP LOCKED 대신, H2·PostgreSQL 둘 다 됨).
 * 결과가 1행일 때만 내 것으로 본다.
 */
public interface TaskGenJobRepository extends JpaRepository<TaskGenJob, String> {

    List<TaskGenJob> findByEnvAndStatusOrderByCreatedAtAsc(String env, String status, Pageable page);

    long countByEnvAndStatus(String env, String status);

    /** 배치(BATCH) 모드로 실행 중인 작업 수(배치 창구가 '모두 기다리는 중인지' 볼 때) */
    long countByEnvAndStatusAndMode(String env, String status, String mode);

    /** 나보다 먼저 만든 대기 작업 수(대기 순번 = 이 값 + 1) */
    long countByEnvAndStatusAndCreatedAtBefore(String env, String status, Instant createdAt);

    List<TaskGenJob> findByBatchIdOrderByCreatedAtAsc(String batchId);

    /** 최근에 만든 작업(실패 포함, 함정 유형을 연달아 같은 것으로 배정하지 않게 TrapTypeService 가 본다) */
    List<TaskGenJob> findTop30ByOrderByCreatedAtDesc();

    /** 최근 끝난 작업(예상 비용 계산용, TaskGenCostService) */
    List<TaskGenJob> findTop200ByStatusAndCostUsdNotNullOrderByFinishedAtDesc(String status);

    /** 내 env 의 대기·실행 중인 작업과, since 이후에 끝났는데 아직 확인하지 않은 작업 */
    @Query("select j from TaskGenJob j where j.env = :env and (j.status in :active or (j.finishedAt >= :since and j.seenAt is null)) order by j.createdAt asc")
    List<TaskGenJob> findActive(@Param("env") String env, @Param("active") Collection<String> active, @Param("since") Instant since);

    /** 끝난 작업 하나를 확인으로. 이미 확인했거나 아직 안 끝났으면 0행(멱등) */
    @Transactional
    @Modifying
    @Query("update TaskGenJob j set j.seenAt = :now where j.id = :id and j.status in :ended and j.seenAt is null")
    void markSeen(@Param("id") String id, @Param("ended") Collection<String> ended, @Param("now") Instant now);

    /** 내 env 의 끝난 작업을 모두 확인으로. 바꾼 행 수 */
    @Transactional
    @Modifying
    @Query("update TaskGenJob j set j.seenAt = :now where j.env = :env and j.status in :ended and j.seenAt is null")
    int markAllSeen(@Param("env") String env, @Param("ended") Collection<String> ended, @Param("now") Instant now);

    /** 대기 → 실행. 1행이면 내가 집은 것 */
    @Transactional
    @Modifying
    @Query("update TaskGenJob j set j.status = 'RUNNING', j.workerId = :worker, j.startedAt = :now, j.heartbeatAt = :now, j.progressAt = :now, j.step = '시작', j.stepKey = null, j.attempt = null, j.stepDetail = null, j.redoKeys = null "
            + "where j.id = :id and j.status = 'QUEUED'")
    int claim(@Param("id") String id, @Param("worker") String worker, @Param("now") Instant now);

    /** 대기·실행 중 작업 취소(과제가 아직 저장되지 않은 것만). 1행이면 취소됨. 돌던 스레드의 이후 쓰기는 상태 조건 때문에 모두 무시된다 */
    @Transactional
    @Modifying
    @Query("update TaskGenJob j set j.status = 'CANCELED', j.finishedAt = :now, j.step = '취소됨', j.stepDetail = null "
            + "where j.id = :id and j.status in ('QUEUED', 'RUNNING') and j.taskCode is null")
    int cancel(@Param("id") String id, @Param("now") Instant now);

    /** 취소된 작업 여부(돌던 스레드와 배치 창구가 다음 호출 전에 본다) */
    boolean existsByIdAndStatus(String id, String status);

    /** 배치 결과를 기다리는 동안 상태 확인이 성공하면 진행으로 본다(단계가 안 바뀌어도 '응답 없음'이 붙지 않게). 실행 중인 작업만 */
    @Transactional
    @Modifying
    @Query("update TaskGenJob j set j.progressAt = :now where j.status = 'RUNNING' and j.id in :ids")
    int touchProgress(@Param("ids") Collection<String> ids, @Param("now") Instant now);

    /** 주어진 작업 중 취소된 것의 id(배치 창구가 기다리는 요청을 풀어 줄 때) */
    @Query("select j.id from TaskGenJob j where j.id in :ids and j.status = 'CANCELED'")
    List<String> findCanceledIds(@Param("ids") Collection<String> ids);

    /** 실패·취소된 작업을 다시 대기로 돌린다(같은 작업 id 라 저장된 호출을 재사용한다). 1행이면 돌아감 */
    @Transactional
    @Modifying
    @Query("update TaskGenJob j set j.status = 'QUEUED', j.workerId = null, j.step = '다시 대기', j.stepKey = null, j.attempt = null, j.stepDetail = null, j.redoKeys = null, "
            + "j.error = null, j.finishedAt = null, j.seenAt = null where j.id = :id and j.status in ('FAILED', 'CANCELED') and j.taskCode is null")
    int retry(@Param("id") String id);

    /**
     * 이 프로세스가 지금 실제로 돌리는 작업(ids)의 heartbeat 만 갱신한다. 서버 단위로 갱신하면 스레드가 죽은 작업도
     * 서버가 살아 있는 동안 계속 살아 있는 것으로 보여 requeueStale 에 잡히지 않는다. ids 는 비어 있으면 안 된다
     */
    @Transactional
    @Modifying
    @Query("update TaskGenJob j set j.heartbeatAt = :now where j.status = 'RUNNING' and j.workerId = :worker and j.id in :ids")
    void heartbeatJobs(@Param("worker") String worker, @Param("ids") Collection<String> ids, @Param("now") Instant now);

    /** 내 env 에서 heartbeat 가 끊긴 실행 중 작업을 대기로 되돌린다(서버가 꺼졌던 것) */
    @Transactional
    @Modifying
    @Query("update TaskGenJob j set j.status = 'QUEUED', j.workerId = null, j.step = '다시 대기', j.stepKey = null, j.attempt = null, j.stepDetail = null, j.redoKeys = null "
            + "where j.env = :env and j.status = 'RUNNING' and j.heartbeatAt < :limit")
    int requeueStale(@Param("env") String env, @Param("limit") Instant limit);

    @Transactional
    @Modifying
    @Query("update TaskGenJob j set j.step = :step, j.stepKey = :key, j.attempt = :attempt, j.stepDetail = :detail, j.redoKeys = :redo, j.costUsd = :cost, j.progressAt = :now "
            + "where j.id = :id and j.status = 'RUNNING' and j.workerId = :worker")
    void updateStep(@Param("id") String id, @Param("worker") String worker, @Param("step") String step, @Param("key") String key,
            @Param("attempt") Integer attempt, @Param("detail") String detail, @Param("redo") String redo, @Param("cost") Double cost,
            @Param("now") Instant now);

    /** 끝남(내가 줍은 실행 중 작업만) */
    @Transactional
    @Modifying
    @Query("update TaskGenJob j set j.status = :status, j.step = :step, j.taskCode = :taskCode, j.passed = :passed, j.checks = :checks, "
            + "j.error = :error, j.costUsd = :cost, j.finishedAt = :now where j.id = :id and j.status = 'RUNNING' and j.workerId = :worker")
    void finish(@Param("id") String id, @Param("worker") String worker, @Param("status") String status, @Param("step") String step,
            @Param("taskCode") String taskCode, @Param("passed") Boolean passed, @Param("checks") String checks,
            @Param("error") String error, @Param("cost") Double cost, @Param("now") Instant now);

    /** 과제를 저장하는 트랜잭션 안에서 작업에 과제 code 를 묶는다(내 RUNNING 작업이고 아직 과제가 없을 때만 1행). 0행이면 저장을 롤백한다 */
    @Transactional
    @Modifying
    @Query("update TaskGenJob j set j.taskCode = :taskCode where j.id = :id and j.status = 'RUNNING' and j.workerId = :worker and j.taskCode is null")
    int claimTask(@Param("id") String id, @Param("worker") String worker, @Param("taskCode") String taskCode);

    /** 이 작업이 아직 그 워커의 것(RUNNING)이고 과제가 저장되지 않았는가(저장 직전 확인) */
    boolean existsByIdAndStatusAndWorkerIdAndTaskCodeIsNull(String id, String status, String workerId);

    /** 관리자 통계: 기간 안에 만든 과제 생성 작업 수와 기록된 비용 합계 */
    interface JobCost {
        long getJobs();
        Double getUsd();
    }

    @org.springframework.data.jpa.repository.Query("select count(j) as jobs, coalesce(sum(j.costUsd), 0) as usd from TaskGenJob j where j.createdAt >= :from and j.createdAt < :to")
    JobCost sumCostBetween(@org.springframework.data.repository.query.Param("from") java.time.Instant from, @org.springframework.data.repository.query.Param("to") java.time.Instant to);
}
