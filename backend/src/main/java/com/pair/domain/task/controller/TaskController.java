package com.pair.domain.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.task.service.TaskCatalogService;
import com.pair.domain.task.dto.TaskDefDto;

@Tag(name = "과제", description = "자가진단용 공개 과제 목록과 상세")
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TaskController {

    private final TaskCatalogService catalog;

    /** track=dev|biz 로 직군을 거를 수 있다 */
    @Operation(summary = "자가진단 과제 목록 조회")
    @GetMapping("/tasks")
    public List<TaskCatalogService.Summary> taskList(@RequestParam(required = false) String track) {
        return catalog.selfTasks(track);
    }

    @Operation(summary = "자가진단 과제 상세 조회")
    @GetMapping("/tasks/{taskId}")
    public TaskDefDto task(@PathVariable String taskId) {
        return catalog.publicSelfDefinition(taskId);
    }
}
