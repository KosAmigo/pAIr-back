package com.pair.domain.exam.controller;

import org.springframework.data.domain.Page;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.exam.dto.ExamAuditLogResponse;
import com.pair.domain.exam.service.ConsoleAccessService;
import com.pair.domain.exam.service.ExamAuditService;
import com.pair.global.error.BadRequestException;
import com.pair.global.security.CurrentUser;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import lombok.RequiredArgsConstructor;

/**
 * 회차·대상자 변경 감사 기록 조회 (읽기 전용: 지우거나 고치는 API 는 없다). 그 회사의 매니저와 관리자만 본다.
 * 감독관은 볼 수 없고, 다른 회사 회차는 404 로 막는다.
 */
@Tag(name = "기업 콘솔: 변경 기록", description = "회차, 대상자 변경 감사 기록 조회 (읽기 전용)")
@RestController
@RequestMapping("/api/console")
@Validated
@RequiredArgsConstructor
public class ExamAuditController {

    private final ExamAuditService audit;
    private final ConsoleAccessService access;

    /** 한 회차의 변경 기록 (최신순) */
    @Operation(summary = "회차 변경 기록 조회 (매니저 이상)")
    @GetMapping("/sessions/{sessionId}/audit-logs")
    public Page<ExamAuditLogResponse> ofSession(CurrentUser user, @PathVariable Long sessionId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        access.requireManager(user);
        access.requireSession(user, sessionId);
        return audit.ofSession(sessionId, page, size);
    }

    /** 회사의 변경 기록 (최신순). 매니저는 자기 회사, 관리자는 companyId 로 회사를 고른다 */
    @Operation(summary = "회사 변경 기록 조회 (매니저 이상)")
    @GetMapping("/audit-logs")
    public Page<ExamAuditLogResponse> ofCompany(CurrentUser user, @RequestParam(required = false) Long companyId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        access.requireManager(user);
        return audit.ofCompany(companyOf(user, companyId), page, size);
    }

    /** 삭제한 회사의 기록도 관리자는 볼 수 있어야 하므로 회사 존재 확인(companyFor)은 하지 않는다 */
    private static Long companyOf(CurrentUser user, Long requested) {
        if (!user.isAdmin()) return user.companyId();
        if (requested == null) throw new BadRequestException("관리자는 companyId 를 넣어야 합니다.");
        return requested;
    }
}
