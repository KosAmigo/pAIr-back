package com.pair.domain.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.rating.dto.SeasonRankingResponse;
import com.pair.domain.rating.entity.RatingEvent;
import com.pair.domain.rating.exception.SeasonNotFoundException;
import com.pair.domain.rating.repository.RatingEventRepository;
import com.pair.domain.rating.service.RatingService;
import com.pair.domain.rating.service.SeasonResultService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 시즌 결과: 원장에서 시즌 끝 MMR·티어·순위를 만들어 저장하고, 공개 + 배치 완료만 순위를 받는다. 비공개도 내 결과는 보인다.
 * 원장 줄을 직접 넣고 지금 시즌을 마감해 본다(지난 시즌은 아직 없을 수 있어서). 다른 테스트 원장과 섞이므로 내 닉네임만 본다.
 */
class SeasonResultIntegrationTest extends BearerIntegrationTest {

    private static final AtomicLong ATTEMPT = new AtomicLong(9_000_000_000L + System.nanoTime() % 1_000_000_000L);

    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired AuthAccountRepository accounts;
    @Autowired RatingEventRepository events;
    @Autowired RatingService ratings;
    @Autowired SeasonResultService seasons;
    @Autowired TaskRepository tasks;
    @Autowired com.pair.domain.credit.service.CreditService credits;
    @Autowired com.pair.domain.credit.repository.CreditLedgerRepository ledger;

    @BeforeEach
    void seed() {
        TestTasks.seed(tasks);
    }

    @Test
    void closingStoresFinalMmrTierAndRankFromLedger() {
        int season = ratings.currentSeason();
        String tag = UUID.randomUUID().toString().substring(0, 6);
        AuthResponse a = player("a" + tag, true, season, 6, 1700);
        player("b" + tag, true, season, 6, 1600);
        AuthResponse c = player("c" + tag, false, season, 6, 1800);   // 비공개
        AuthResponse d = player("d" + tag, true, season, 2, 1650);    // 배치 중

        seasons.close(season);
        SeasonRankingResponse view = seasons.page(season, a.user().id(), true, 0, 100);
        SeasonRankingResponse.Entry ea = entry(view, "a" + tag);
        SeasonRankingResponse.Entry eb = entry(view, "b" + tag);
        assertThat(ea.rank()).isLessThan(eb.rank());
        assertThat(ea.mmr()).isEqualTo(1700);
        assertThat(ea.tier()).isNotNull();
        assertThat(ea.me()).isTrue();
        assertThat(entry(view, "c" + tag)).isNull();   // 비공개는 순위 없음
        assertThat(entry(view, "d" + tag)).isNull();   // 배치 중은 순위 없음
        assertThat(view.me().rank()).isEqualTo(ea.rank());

        SeasonRankingResponse.Me hidden = seasons.page(season, c.user().id(), true, 0, 100).me();
        assertThat(hidden.mmr()).isEqualTo(1800);
        assertThat(hidden.rank()).isNull();
        assertThat(hidden.tier()).isNotNull();          // 참고 티어
        SeasonRankingResponse.Me placing = seasons.page(season, d.user().id(), true, 0, 100).me();
        assertThat(placing.tier()).isNull();
        assertThat(placing.ratedCount()).isEqualTo(2);

        // 티어 보상: 순위가 있는 사람만, 그 티어 금액만큼. 비공개·배치 중은 없음
        java.util.Map<String, Integer> rewards = ratings.tierRewards();
        assertThat(view.me().rewardCredits()).isEqualTo(rewards.get(ea.tier()));
        assertThat(credits.tierReward(a.user().id(), season)).isEqualTo(rewards.get(ea.tier()));
        assertThat(credits.tierReward(c.user().id(), season)).isNull();
        assertThat(credits.tierReward(d.user().id(), season)).isNull();
        int balanceAfterFirst = credits.balance(a.user().id());

        // 다시 마감해도 같은 결과(원장에서 다시 만든다)이고 보상은 두 번 주지 않는다
        seasons.close(season);
        assertThat(entry(seasons.page(season, a.user().id(), true, 0, 100), "a" + tag).rank()).isEqualTo(ea.rank());
        assertThat(credits.balance(a.user().id())).isEqualTo(balanceAfterFirst);
        assertThat(ledger.findAll()).filteredOn(l -> "TIER_REWARD".equals(l.getReason()) && l.getSeasonId() != null
                && l.getSeasonId() == season && credits.tierReward(a.user().id(), season) != null).isNotEmpty();
    }

    @Test
    void unknownSeasonAndTaskSeasonParam() throws Exception {
        assertThatThrownBy(() -> seasons.page(9999, null, false, 0, 10)).isInstanceOf(SeasonNotFoundException.class);
        AuthResponse a = player("x" + UUID.randomUUID().toString().substring(0, 6), true, ratings.currentSeason(), 0, 1500);
        String bearer = "Bearer " + a.token();
        mvc.perform(get("/api/rankings/seasons").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(get("/api/tasks/" + TestTasks.SELF_DEV + "/ranking").param("season", "9999").header("Authorization", bearer))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/tasks/" + TestTasks.SELF_DEV + "/ranking").param("season", "0").header("Authorization", bearer))
                .andExpect(status().isOk());
    }

    /** 닉네임·공개 여부를 정하고, 그 시즌 원장 n 줄(마지막 MMR = finalMmr)을 넣은 회원 */
    private AuthResponse player(String nickname, boolean open, int season, int n, double finalMmr) {
        AuthResponse signed = AuthTestSupport.signup(auth, mail, "시즌", "season-" + UUID.randomUUID() + "@example.com");
        AuthAccount account = accounts.findById(signed.user().id()).orElseThrow();
        account.changeNickname(nickname, nickname.toLowerCase());
        account.changeRankingPublic(open);
        accounts.saveAndFlush(account);
        Instant at = Instant.now().minusSeconds(3600);
        for (int i = 0; i < n; i++) {
            double after = i == n - 1 ? finalMmr : 1500 + i;
            events.save(new RatingEvent(ATTEMPT.incrementAndGet(), RatingEvent.Type.FIRST_ATTEMPT, account.getId(), 1L, season,
                    70, 0.6, 120, 1500, after, 1450, at.plusSeconds(i), at));
        }
        events.flush();
        return signed;
    }

    private static SeasonRankingResponse.Entry entry(SeasonRankingResponse view, String nickname) {
        return view.entries().stream().filter(e -> e.nickname().equals(nickname)).findFirst().orElse(null);
    }
}
