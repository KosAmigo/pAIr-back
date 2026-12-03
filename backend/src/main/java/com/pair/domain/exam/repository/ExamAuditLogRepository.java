package com.pair.domain.exam.repository;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

import com.pair.domain.exam.entity.ExamAuditLog;

/** 감사 기록 저장소. 지우기·고치기 메서드는 일부러 열지 않는다 (JpaRepository 를 상속하지 않는다) */
public interface ExamAuditLogRepository extends Repository<ExamAuditLog, Long> {

    ExamAuditLog save(ExamAuditLog log);

    Page<ExamAuditLog> findBySessionIdOrderByIdDesc(Long sessionId, Pageable page);

    Page<ExamAuditLog> findByCompanyIdOrderByIdDesc(Long companyId, Pageable page);

    List<ExamAuditLog> findBySessionIdOrderByIdAsc(Long sessionId);
}
