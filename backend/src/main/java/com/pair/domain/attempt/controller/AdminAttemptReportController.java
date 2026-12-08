package com.pair.domain.attempt.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.attempt.dto.AttemptReportHistoryResponse;
import com.pair.domain.attempt.service.AttemptReportHistoryService;
import com.pair.global.error.ForbiddenException;
import com.pair.global.security.CurrentUser;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/** 관리자용: 다시 채점으로 바뀌기 전의 이전 리포트 이력. 리포트 조회(/api/attempts/{id}/report)는 늘 최신 하나만 돌려준다 */
@Tag(name = "관리자 리포트 이력", description = "다시 채점 전의 이전 리포트 이력 조회(관리자)")
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminAttemptReportController {

    private final AttemptReportHistoryService histories;

    @Operation(summary = "이전 리포트 이력 조회(관리자 전용)")
    @GetMapping("/attempts/{id}/report-history")
    public List<AttemptReportHistoryResponse> reportHistory(CurrentUser user, @PathVariable long id) {
        if (!user.isAdmin()) throw new ForbiddenException("관리자 권한이 필요합니다.");
        return histories.list(id);
    }
}
