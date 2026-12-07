package com.pair.domain.report.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.report.dto.CandidateSummaryResponse;
import com.pair.domain.report.service.CandidateSummaryService;

/** 실전 응시자 본인용 요약. 경로가 /api/attempts/{id}/** 라 초대 토큰 확인(AttemptOwnerInterceptor)을 그대로 받는다 */
@Tag(name = "응시자 요약", description = "실전 응시자 본인용 요약")
@RestController
@RequestMapping("/api/attempts")
@RequiredArgsConstructor
public class CandidateSummaryController {

    private final CandidateSummaryService summaries;

    @Operation(summary = "실전 응시자 본인용 요약 조회")
    @GetMapping("/{id}/summary")
    public CandidateSummaryResponse summary(@PathVariable String id) {
        return summaries.summary(Long.parseLong(id));
    }
}
