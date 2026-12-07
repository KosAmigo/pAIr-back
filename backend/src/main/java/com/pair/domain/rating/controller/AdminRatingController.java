package com.pair.domain.rating.controller;

import com.pair.domain.rating.dto.RatingRebuildResponse;
import com.pair.domain.rating.service.RankingService;
import com.pair.domain.rating.service.RatingService;
import com.pair.domain.rating.service.SeasonResultService;
import com.pair.global.error.ForbiddenException;
import com.pair.global.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 MMR 관리. 지금은 기존 응시 기록으로 처음부터 다시 계산하기만 있다(수치 보정·첫 반영) */
@RestController
@RequestMapping("/api/admin/ratings")
@RequiredArgsConstructor
@Tag(name = "관리자 MMR", description = "MMR 전체 재계산(관리자 전용)")
public class AdminRatingController {

    private final RatingService ratings;
    private final RankingService rankings;
    private final SeasonResultService seasons;

    @Operation(summary = "응시 기록으로 MMR 전체 재계산")
    @PostMapping("/rebuild")
    public RatingRebuildResponse rebuild(CurrentUser user) {
        if (!user.isAdmin()) throw new ForbiddenException("관리자 권한이 필요합니다.");
        RatingRebuildResponse result = ratings.rebuild();
        // MMR 이 통째로 바뀌었으니 티어 경계값도 바로 다시 계산한다
        rankings.refreshCutoffs();
        // 지난 시즌 결과도 원장에서 다시 만들도록 지운다(다음 조회 때 다시 저장)
        seasons.clear();
        return result;
    }
}
