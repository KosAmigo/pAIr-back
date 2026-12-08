package com.pair.domain.taskstar.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.pair.domain.taskstar.dto.TaskStarDetailResponse;
import com.pair.domain.taskstar.dto.TaskStarRequest;
import com.pair.domain.taskstar.dto.TaskStarStateResponse;
import com.pair.domain.taskstar.service.TaskStarService;
import com.pair.global.security.CurrentUser;

import lombok.RequiredArgsConstructor;

/**
 * 과제 별점. 응시 경로(/api/attempts/{id}/stars)는 응시 주인 검사(AttemptOwnerInterceptor)를 그대로 받는다.
 * 팝업(/api/tasks/{code}/stars)은 로그인한 누구나 본다.
 */
@Tag(name = "과제 별점", description = "응시 후 과제 별점 주기와 과제별 별점 현황")
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TaskStarController {

    private final TaskStarService stars;

    @Operation(summary = "내 별점과 별점 가능 여부 조회")
    @GetMapping("/attempts/{id}/stars")
    public TaskStarStateResponse state(CurrentUser user, @PathVariable String id) {
        return stars.state(user, Long.parseLong(id));
    }

    @Operation(summary = "과제 별점 주기, 수정")
    @PostMapping("/attempts/{id}/stars")
    public TaskStarStateResponse rate(CurrentUser user, @PathVariable String id, @Valid @RequestBody TaskStarRequest req) {
        return stars.rate(user, Long.parseLong(id), req.stars());
    }

    @Operation(summary = "과제 별점 평균과 점수 구간별 평균 조회")
    @GetMapping("/tasks/{code}/stars")
    public TaskStarDetailResponse detail(@PathVariable String code) {
        return stars.detail(code);
    }
}
