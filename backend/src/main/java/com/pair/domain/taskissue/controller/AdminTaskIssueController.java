package com.pair.domain.taskissue.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.taskissue.dto.AdminTaskIssueResponse;
import com.pair.domain.taskissue.dto.TaskIssuePageResponse;
import com.pair.domain.taskissue.dto.TaskIssueStatusRequest;
import com.pair.domain.taskissue.entity.TaskIssue;
import com.pair.domain.taskissue.service.TaskIssueService;
import com.pair.global.security.CurrentUser;
import jakarta.validation.Valid;

@Tag(name = "과제 문제 신고 관리", description = "접수된 과제 문제 신고 조회와 처리 상태 변경 (관리자 전용)")
@RestController
@RequestMapping("/api/admin/task-issues")
@RequiredArgsConstructor
public class AdminTaskIssueController {
    private final TaskIssueService issues;

    @Operation(summary = "과제 문제 신고 목록 조회")
    @GetMapping
    public TaskIssuePageResponse list(CurrentUser user,
            @RequestParam(required = false) String taskId,
            @RequestParam(required = false) TaskIssue.Category category,
            @RequestParam(required = false) TaskIssue.Status status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        user.requireAdmin();
        return issues.list(taskId, category, status, page, size);
    }

    @Operation(summary = "신고 처리 상태 변경")
    @PatchMapping("/{issueId}/status")
    public AdminTaskIssueResponse changeStatus(CurrentUser user, @PathVariable long issueId,
            @Valid @RequestBody TaskIssueStatusRequest request) {
        user.requireAdmin();
        return issues.changeStatus(issueId, request.status());
    }
}
