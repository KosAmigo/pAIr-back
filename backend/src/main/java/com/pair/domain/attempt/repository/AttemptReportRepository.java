package com.pair.domain.attempt.repository;

import com.pair.domain.attempt.entity.AttemptReport;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AttemptReportRepository extends JpaRepository<AttemptReport, Long> {
    /** 리포트 내용만 바꾼다. 갱신 시각(updatedAt)은 그대로 둔다: MMR 반영 순서가 이 시각을 쓴다. 바뀐 행 수 */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update AttemptReport r set r.report = :report where r.attemptId = :id")
    int replaceReport(@org.springframework.data.repository.query.Param("id") Long id, @org.springframework.data.repository.query.Param("report") String report);


    /** 관리자 통계: 응시 모드와 리포트 JSON (점수는 서비스에서 읽는다) */
    interface ModeReport {
        com.pair.domain.attempt.entity.Attempt.Mode getMode();
        Long getTaskId();
        String getReport();
    }

    /** 기간 안에 시작한 응시의 리포트. 응시 수 집계(AttemptRepository.countByModeBetween)와 같은 조건 */
    @org.springframework.data.jpa.repository.Query("""
            select a.mode as mode, a.taskId as taskId, r.report as report from AttemptReport r, com.pair.domain.attempt.entity.Attempt a
            where r.attemptId = a.id and a.deletedAt is null and a.startedAt >= :from and a.startedAt < :to
              and (a.userId is null or a.userId not in (select u.id from com.pair.domain.auth.entity.AuthAccount u where u.role = com.pair.global.security.CurrentUser.Role.ADMIN))
            """)
    java.util.List<ModeReport> findReportsBetween(@org.springframework.data.repository.query.Param("from") java.time.Instant from, @org.springframework.data.repository.query.Param("to") java.time.Instant to);

    /** 관리자 회원 목록: 회원의 자가진단 리포트 (지운 응시 제외) */
    @SuppressWarnings("unused") // 스프링 데이터가 구현하는 조회 결과 인터페이스
    interface UserReport {
        Long getUserId();
        String getReport();
    }

    @org.springframework.data.jpa.repository.Query("""
            select a.userId as userId, r.report as report from AttemptReport r, com.pair.domain.attempt.entity.Attempt a
            where r.attemptId = a.id and a.userId in :userIds and a.deletedAt is null
              and a.mode = com.pair.domain.attempt.entity.Attempt.Mode.SELF
            """)
    java.util.List<UserReport> findSelfReportsOfUsers(@org.springframework.data.repository.query.Param("userIds") java.util.Collection<Long> userIds);

    /** 과제별 최고점 랭킹: 그 과제의 자가진단 응시 리포트(복기 분기 포함, 지운 응시 제외)와 응시자의 닉네임·공개 여부. 일반 회원만 */
    interface TaskReportRow {
        Long getUserId();
        Long getAttemptId();
        Long getForkedFrom();
        String getReport();
        java.time.Instant getScoredAt();
        String getNickname();
        boolean getRankingPublic();
    }

    @org.springframework.data.jpa.repository.Query("""
            select a.userId as userId, a.id as attemptId, a.forkedFromCheckpointId as forkedFrom, r.report as report,
                   r.updatedAt as scoredAt, u.nickname as nickname, u.rankingPublic as rankingPublic
            from AttemptReport r, com.pair.domain.attempt.entity.Attempt a, com.pair.domain.auth.entity.AuthAccount u
            where r.attemptId = a.id and u.id = a.userId
              and a.taskId in (select t.id from com.pair.domain.task.entity.Task t where t.id = :taskId or t.baseTaskId = :taskId)
              and a.mode = com.pair.domain.attempt.entity.Attempt.Mode.SELF and a.deletedAt is null
              and u.role = com.pair.global.security.CurrentUser.Role.USER and u.memberStatus = 'ACTIVE'
              and r.updatedAt >= :from and r.updatedAt < :to
            """)
    java.util.List<TaskReportRow> findTaskReports(@org.springframework.data.repository.query.Param("taskId") Long taskId,
                                                  @org.springframework.data.repository.query.Param("from") java.time.Instant from,
                                                  @org.springframework.data.repository.query.Param("to") java.time.Instant to);
}
