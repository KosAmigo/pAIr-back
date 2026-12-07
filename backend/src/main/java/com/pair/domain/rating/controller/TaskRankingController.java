package com.pair.domain.rating.controller;

import com.pair.domain.rating.dto.TaskRankingResponse;
import com.pair.domain.rating.service.TaskRankingService;
import com.pair.global.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 과제별 최고점 랭킹 (로그인한 사람). season 을 주면 그 시즌(지난 시즌 보기), 없으면 이번 시즌. 내 기록은 일반 회원에게만 */
@RestController
@RequestMapping("/api/tasks")
@RequiredArgsConstructor
@Tag(name = "과제 랭킹", description = "과제별 최고점 랭킹")
public class TaskRankingController {

    private final TaskRankingService rankings;

    @Operation(summary = "과제별 최고점 랭킹 조회(시즌 선택)")
    @GetMapping("/{taskId}/ranking")
    public TaskRankingResponse ranking(CurrentUser user, @PathVariable String taskId,
                                       @RequestParam(required = false) Integer season,
                                       @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return rankings.page(taskId, user.role() == CurrentUser.Role.USER ? user.userId() : null, season, page, size);
    }
}
