package com.pair.domain.taskissue.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.taskissue.dto.TaskIssueRequest;
import com.pair.domain.taskissue.dto.TaskIssueResponse;
import com.pair.domain.taskissue.service.TaskIssueService;
import com.pair.global.security.CurrentUser;
import jakarta.validation.Valid;

@Tag(name = "과제 문제 신고", description = "과제에서 발견한 문제 신고 접수")
@RestController
@RequestMapping("/api/task-issues")
@RequiredArgsConstructor
public class TaskIssueController {
    private final TaskIssueService issues;

    @Operation(summary = "과제 문제 신고 접수")
    @PostMapping
    public TaskIssueResponse submit(CurrentUser user, @Valid @RequestBody TaskIssueRequest request) {
        return issues.submit(user, request);
    }
}
