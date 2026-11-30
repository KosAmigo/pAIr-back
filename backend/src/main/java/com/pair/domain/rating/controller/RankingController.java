package com.pair.domain.rating.controller;

import com.pair.domain.rating.dto.RankingResponse;
import com.pair.domain.rating.dto.SeasonRankingResponse;
import com.pair.domain.rating.dto.SeasonSummaryResponse;
import com.pair.domain.rating.service.RankingService;
import com.pair.domain.rating.service.SeasonResultService;
import java.util.List;
import org.springframework.web.bind.annotation.PathVariable;
import com.pair.global.security.CurrentUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** MMR 랭킹 (로그인한 사람). 내 기록은 일반 회원에게만 */
@RestController
@RequestMapping("/api/rankings")
public class RankingController {

    private final RankingService rankings;
    private final SeasonResultService seasons;

    public RankingController(RankingService rankings, SeasonResultService seasons) {
        this.rankings = rankings;
        this.seasons = seasons;
    }

    /** 끝난 시즌 목록(최근 것부터) */
    @GetMapping("/seasons")
    public List<SeasonSummaryResponse> seasons(CurrentUser user) {
        return seasons.seasons();
    }

    /** 끝난 시즌 하나의 최종 순위 */
    @GetMapping("/seasons/{season}")
    public SeasonRankingResponse season(CurrentUser user, @PathVariable int season,
                                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return seasons.page(season, user.userId(), user.role() == CurrentUser.Role.USER, page, size);
    }

    @GetMapping
    public RankingResponse rankings(CurrentUser user, @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "50") int size) {
        return rankings.page(user.userId(), user.role() == CurrentUser.Role.USER, page, size);
    }
}
