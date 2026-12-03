package com.pair.domain.task.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.task.dto.TaskExposureResponse;
import com.pair.domain.task.service.TaskExposureReportService;
import com.pair.global.security.CurrentUser;

/** 관리자 과제 교체 목록. 교체는 기존 숨기기(POST /api/console/tasks/{id}/hide)를 쓴다 */
@RestController
@RequestMapping("/api/admin/tasks")
@RequiredArgsConstructor
public class TaskExposureController {

    private final TaskExposureReportService report;

    @GetMapping("/exposure")
    public TaskExposureResponse exposure(CurrentUser user) {
        user.requireAdmin();
        return report.report();
    }
}
