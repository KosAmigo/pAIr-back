package com.pair.domain.rating.controller;

import com.pair.domain.rating.dto.TaskRecommendationResponse;
import com.pair.domain.rating.service.TaskRecommendationService;
import com.pair.global.security.CurrentUser;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** MMR 에 맞는 과제 추천. 일반 회원만(관리자·기업 계정은 빈 목록) */
@RestController
@RequestMapping("/api/recommendations")
public class TaskRecommendationController {

    private final TaskRecommendationService recommendations;

    public TaskRecommendationController(TaskRecommendationService recommendations) {
        this.recommendations = recommendations;
    }

    @GetMapping("/tasks")
    public List<TaskRecommendationResponse> tasks(CurrentUser user, @RequestParam(defaultValue = "3") int limit) {
        if (user.role() != CurrentUser.Role.USER) return List.of();
        return recommendations.recommend(user.userId(), limit);
    }
}
