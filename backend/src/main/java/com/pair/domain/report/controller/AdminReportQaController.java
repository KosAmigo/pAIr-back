package com.pair.domain.report.controller;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.report.dto.ReportQaRequest;
import com.pair.domain.report.dto.ReportQaResponse;
import com.pair.domain.report.service.ReportQaAgentService;
import com.pair.domain.report.service.ReportQaMaterialService;
import com.pair.global.config.ReportQaProperties;
import com.pair.global.error.ForbiddenException;
import com.pair.global.error.NotFoundException;
import com.pair.global.security.CurrentUser;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/** 관리자용: 응시 리포트에 질문하면 채점 결과와 과제에서 인용해 답한다. 스위치(pair.report-qa.mode)가 꺼져 있으면 404 */
@Tag(name = "관리자 리포트 질문", description = "응시 리포트 근거 질문 에이전트(관리자)")
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminReportQaController {

    private final ReportQaProperties props;
    private final ReportQaMaterialService materials;
    private final ReportQaAgentService agent;

    @Operation(summary = "응시 리포트에 근거 질문(관리자 전용)")
    @PostMapping("/attempts/{id}/report/ask")
    public ReportQaResponse ask(CurrentUser user, @PathVariable long id, @Valid @RequestBody ReportQaRequest request) {
        if (!user.isAdmin()) throw new ForbiddenException("관리자 권한이 필요합니다.");
        if (!props.enabled()) throw new NotFoundException("REPORT_QA_OFF", "리포트 질문 기능이 꺼져 있습니다.");
        return agent.ask(materials.load(id), request.question());
    }
}
