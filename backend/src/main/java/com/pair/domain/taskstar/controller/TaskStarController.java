package com.pair.domain.taskstar.controller;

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
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TaskStarController {

    private final TaskStarService stars;

    @GetMapping("/attempts/{id}/stars")
    public TaskStarStateResponse state(CurrentUser user, @PathVariable String id) {
        return stars.state(user, Long.parseLong(id));
    }

    @PostMapping("/attempts/{id}/stars")
    public TaskStarStateResponse rate(CurrentUser user, @PathVariable String id, @RequestBody TaskStarRequest req) {
        return stars.rate(user, Long.parseLong(id), req.stars());
    }

    @GetMapping("/tasks/{code}/stars")
    public TaskStarDetailResponse detail(@PathVariable String code) {
        return stars.detail(code);
    }
}
