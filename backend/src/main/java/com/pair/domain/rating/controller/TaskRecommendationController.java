package com.pair.domain.rating.controller;

import com.pair.domain.rating.dto.TaskRecommendationResponse;
import com.pair.domain.rating.service.TaskRecommendationService;
import com.pair.global.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** MMR 에 맞는 과제 추천. 일반 회원만(관리자·기업 계정은 빈 목록) */
@RestController
@RequestMapping("/api/recommendations")
@RequiredArgsConstructor
@Tag(name = "과제 추천", description = "MMR 에 맞는 과제 추천")
public class TaskRecommendationController {

    private final TaskRecommendationService recommendations;

    @Operation(summary = "내 MMR 에 맞는 과제 추천(일반 회원만)")
    @GetMapping("/tasks")
    public List<TaskRecommendationResponse> tasks(CurrentUser user, @RequestParam(defaultValue = "3") int limit) {
        if (user.role() != CurrentUser.Role.USER) return List.of();
        return recommendations.recommend(user.userId(), limit);
    }
}
