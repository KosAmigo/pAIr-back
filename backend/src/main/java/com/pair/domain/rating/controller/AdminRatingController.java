package com.pair.domain.rating.controller;

import com.pair.domain.rating.dto.RatingRebuildResponse;
import com.pair.domain.rating.service.RatingService;
import com.pair.global.error.ForbiddenException;
import com.pair.global.security.CurrentUser;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 MMR 관리. 지금은 기존 응시 기록으로 처음부터 다시 계산하기만 있다(수치 보정·첫 반영) */
@RestController
@RequestMapping("/api/admin/ratings")
public class AdminRatingController {

    private final RatingService ratings;

    public AdminRatingController(RatingService ratings) {
        this.ratings = ratings;
    }

    @PostMapping("/rebuild")
    public RatingRebuildResponse rebuild(CurrentUser user) {
        if (!user.isAdmin()) throw new ForbiddenException("관리자 권한이 필요합니다.");
        return ratings.rebuild();
    }
}
