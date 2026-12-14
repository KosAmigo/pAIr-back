package com.pair.domain.report.controller;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.report.dto.ReportQaRequest;
import com.pair.domain.report.dto.ReportQaResponse;
import com.pair.domain.report.service.ReportAskService;
import com.pair.global.security.CurrentUser;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * 리포트 근거 질문. 관리자와 그 회차의 기업 담당자는 전체 모드(무료), 자가진단 응시 본인은 응시자 모드(크레딧 차감, 숨은 자료 제외).
 * 실전 응시자는 403, 스위치(pair.report-qa.mode)가 꺼져 있으면 404
 */
@Tag(name = "리포트 질문", description = "응시 리포트 근거 질문 에이전트(응시자, 콘솔 담당자, 관리자)")
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ReportAskController {

    private final ReportAskService asks;

    @Operation(summary = "응시 리포트에 근거 질문",
            description = "자가진단 본인은 질문마다 크레딧 차감(답을 못 만들면 환불, 부족하면 402), 담당자와 관리자는 무료. 분당 5회 제한(429)")
    @PostMapping("/attempts/{id}/report/ask")   // 경로 변수 이름 id: AttemptOwnerInterceptor 가 이 이름으로 응시 주인을 확인한다
    public ReportQaResponse ask(CurrentUser user, @PathVariable long id, @Valid @RequestBody ReportQaRequest request) {
        return asks.ask(user, id, request.question());
    }
}
