package com.pair.domain.rating.controller;

import com.pair.domain.rating.dto.RankingResponse;
import com.pair.domain.rating.dto.SeasonRankingResponse;
import com.pair.domain.rating.dto.SeasonSummaryResponse;
import com.pair.domain.rating.service.RankingService;
import com.pair.domain.rating.service.SeasonResultService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import com.pair.global.security.CurrentUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** MMR 랭킹 (로그인한 사람). 내 기록은 일반 회원에게만 */
@RestController
@RequestMapping("/api/rankings")
@RequiredArgsConstructor
@Tag(name = "랭킹", description = "MMR 랭킹과 지난 시즌 순위")
public class RankingController {

    private final RankingService rankings;
    private final SeasonResultService seasons;

    /** 끝난 시즌 목록(최근 것부터) */
    @Operation(summary = "끝난 시즌 목록 조회")
    @GetMapping("/seasons")
    public List<SeasonSummaryResponse> seasons(@SuppressWarnings("unused") /* 로그인 필수(401)용 */ CurrentUser user) {
        return seasons.seasons();
    }

    /** 끝난 시즌 하나의 최종 순위 */
    @Operation(summary = "끝난 시즌 최종 순위 조회")
    @GetMapping("/seasons/{season}")
    public SeasonRankingResponse season(CurrentUser user, @PathVariable int season,
                                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return seasons.page(season, user.userId(), user.role() == CurrentUser.Role.USER, page, size);
    }

    @Operation(summary = "MMR 랭킹 조회(페이지)")
    @GetMapping
    public RankingResponse rankings(CurrentUser user, @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "50") int size) {
        return rankings.page(user.userId(), user.role() == CurrentUser.Role.USER, page, size);
    }
}
