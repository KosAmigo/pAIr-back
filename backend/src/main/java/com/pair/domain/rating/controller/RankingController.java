package com.pair.domain.rating.controller;

import com.pair.domain.rating.dto.RankingResponse;
import com.pair.domain.rating.service.RankingService;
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

    public RankingController(RankingService rankings) {
        this.rankings = rankings;
    }

    @GetMapping
    public RankingResponse rankings(CurrentUser user, @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "50") int size) {
        return rankings.page(user.userId(), user.role() == CurrentUser.Role.USER, page, size);
    }
}
