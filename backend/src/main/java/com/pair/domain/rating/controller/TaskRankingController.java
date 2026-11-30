package com.pair.domain.rating.controller;

import com.pair.domain.rating.dto.TaskRankingResponse;
import com.pair.domain.rating.service.TaskRankingService;
import com.pair.global.security.CurrentUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 과제별 최고점 랭킹 (로그인한 사람). season 을 주면 그 시즌(지난 시즌 보기), 없으면 이번 시즌. 내 기록은 일반 회원에게만 */
@RestController
@RequestMapping("/api/tasks")
public class TaskRankingController {

    private final TaskRankingService rankings;

    public TaskRankingController(TaskRankingService rankings) {
        this.rankings = rankings;
    }

    @GetMapping("/{taskId}/ranking")
    public TaskRankingResponse ranking(CurrentUser user, @PathVariable String taskId,
                                       @RequestParam(required = false) Integer season,
                                       @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return rankings.page(taskId, user.role() == CurrentUser.Role.USER ? user.userId() : null, season, page, size);
    }
}
