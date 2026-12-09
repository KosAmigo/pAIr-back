package com.pair.domain.monitoring.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.monitoring.dto.MonitoringResponse;
import com.pair.domain.monitoring.dto.MonitoringResponse.Range;
import com.pair.domain.monitoring.service.MonitoringService;
import com.pair.global.error.BadRequestException;
import com.pair.global.error.ForbiddenException;
import com.pair.global.security.CurrentUser;

/** 관리자 콘솔 서버 현황 (ADMIN) */
@RestController
@RequestMapping("/api/admin/monitoring")
@RequiredArgsConstructor
@Tag(name = "서버 현황", description = "서버 지표 요약과 최근 15분 기록(관리자 전용)")
public class AdminMonitoringController {

    private final MonitoringService monitoring;

    @Operation(summary = "서버 현황 조회", description = "range: 10m(기본), 30m, 1h, 24h")
    @GetMapping
    public MonitoringResponse snapshot(CurrentUser user, @RequestParam(required = false) String range) {
        if (!user.isAdmin()) throw new ForbiddenException("관리자 권한이 필요합니다.");
        Range parsed = Range.of(range);
        if (parsed == null) throw new BadRequestException("range 는 10m, 30m, 1h, 24h 중 하나여야 합니다.");
        return monitoring.snapshot(parsed);
    }
}
