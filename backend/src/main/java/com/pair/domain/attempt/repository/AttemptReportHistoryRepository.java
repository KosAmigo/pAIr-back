package com.pair.domain.attempt.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.pair.domain.attempt.entity.AttemptReportHistory;

public interface AttemptReportHistoryRepository extends JpaRepository<AttemptReportHistory, Long> {

    /** 응시의 이전 리포트, 최근에 남긴 것부터 */
    List<AttemptReportHistory> findByAttemptIdOrderByIdDesc(Long attemptId);
}
