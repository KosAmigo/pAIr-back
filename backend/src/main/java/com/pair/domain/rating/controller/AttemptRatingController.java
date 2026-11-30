package com.pair.domain.rating.controller;

import com.pair.domain.rating.dto.AttemptRatingResponse;
import com.pair.domain.rating.service.RatingService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 응시 하나의 MMR 변화. 경로가 /api/attempts/{id}/** 라 응시 주인 검사(AttemptOwnerInterceptor)를 그대로 받는다 */
@RestController
@RequestMapping("/api/attempts")
public class AttemptRatingController {

    private final RatingService ratings;

    public AttemptRatingController(RatingService ratings) {
        this.ratings = ratings;
    }

    @GetMapping("/{id}/rating")
    public AttemptRatingResponse rating(@PathVariable String id) {
        return ratings.change(Long.parseLong(id));
    }
}
