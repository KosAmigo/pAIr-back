package com.pair.domain.taskgen.controller;

import com.pair.domain.taskgen.dto.TaskFixEvalRequest;
import com.pair.domain.taskgen.dto.TaskFixEvalResponse;
import com.pair.domain.taskgen.dto.TaskFixResultDto;
import com.pair.domain.taskgen.dto.TaskFixRunRequest;
import com.pair.domain.taskgen.service.TaskFixEvalService;
import com.pair.domain.taskgen.service.TaskFixWorkflowService;
import com.pair.global.error.BadRequestException;
import com.pair.global.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 저장된 과제 고치기 건식 실행 API(관리자 전용). 사본에서 고치고 검사한 결과만 돌려주고 원본과 DB 는 건드리지 않는다.
 * 기본은 꺼져 있다: pair.task-fix.enabled=true 일 때만 열린다
 */
@Tag(name = "과제 고치기(건식)", description = "저장된 과제의 사본을 고치고 검사한 결과만 돌려준다 (관리자 전용, 기본 꺼짐)")
@RestController
@RequestMapping("/api/admin/task-fix")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "pair.task-fix.enabled", havingValue = "true")
public class TaskFixController {

    private final TaskFixWorkflowService workflow;
    private final TaskFixEvalService eval;

    @Operation(summary = "과제 사본 고치기 건식 실행")
    @PostMapping("/dry-run")
    public TaskFixResultDto dryRun(CurrentUser user, @RequestBody TaskFixRunRequest request) {
        user.requireAdmin();
        if (request == null || request.task() == null || request.findings() == null) throw new BadRequestException("task 와 findings 가 필요합니다");
        return workflow.run(request.task(), request.findings(), request.options());
    }

    @Operation(summary = "평가 세트 건식 실행")
    @PostMapping("/eval")
    public TaskFixEvalResponse evaluate(CurrentUser user, @RequestBody(required = false) TaskFixEvalRequest request) {
        user.requireAdmin();
        return eval.run(request == null ? null : request.resource(), request == null ? null : request.options());
    }
}
