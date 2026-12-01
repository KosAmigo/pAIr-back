package com.pair.domain.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.rating.entity.UserRating;
import com.pair.domain.rating.repository.UserRatingRepository;
import com.pair.domain.rating.service.RankingService;
import com.pair.domain.rating.service.RatingService;
import com.pair.global.config.BearerIntegrationTest;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/**
 * MMR 랭킹 API: 공개 동의자만 목록에, 배치 중 표시, 비공개도 내 기록은 보임, 로그인 필요.
 * 같은 H2 를 다른 테스트와 나눠 쓰므로 내가 만든 닉네임만 찾아 본다.
 */
class RankingIntegrationTest extends BearerIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired AuthAccountRepository accounts;
    @Autowired UserRatingRepository userRatings;
    @Autowired RatingService ratings;
    @Autowired RankingService rankings;

    @Test
    void listShowsPublicPlayersAndMeSeesMyOwnRecord() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        AuthResponse top = player("a" + tag, true, 1700, 6);
        player("b" + tag, true, 1600, 6);
        AuthResponse hidden = player("c" + tag, false, 1800, 6);
        player("d" + tag, true, 1650, 2);
        rankings.refreshCutoffs();

        JsonNode body = rankings(top.token());
        JsonNode a = Objects.requireNonNull(entry(body, "a" + tag));
        JsonNode b = Objects.requireNonNull(entry(body, "b" + tag));
        JsonNode d = Objects.requireNonNull(entry(body, "d" + tag));
        assertThat(a.get("rank").asInt()).isLessThan(b.get("rank").asInt());
        assertThat(a.get("status").asText()).isEqualTo("RANKED");
        assertThat(a.get("tier").isTextual()).isTrue();
        assertThat(a.get("me").asBoolean()).isTrue();
        assertThat(d.get("status").asText()).isEqualTo("PLACEMENT");
        assertThat(d.get("tier").isNull()).isTrue();
        assertThat(entry(body, "c" + tag)).isNull(); // 비공개는 목록에 없다
        assertThat(body.get("me").get("rank").asInt()).isEqualTo(a.get("rank").asInt());
        assertThat(body.get("season").get("id").asInt()).isEqualTo(ratings.currentSeason());

        // 비공개 사용자도 내 MMR·참고 티어는 본다(순위는 없음)
        JsonNode me = rankings(hidden.token()).get("me");
        assertThat(me.get("rankingPublic").asBoolean()).isFalse();
        assertThat(me.get("mmr").asInt()).isEqualTo(1800);
        assertThat(me.get("rank").isNull()).isTrue();
        assertThat(me.get("tier").isTextual()).isTrue();
    }

    @Test
    void needsLogin() throws Exception {
        mvc.perform(get("/api/rankings")).andExpect(status().isUnauthorized());
    }

    /** 닉네임·공개 여부·MMR·반영 횟수를 정한 회원(이번 시즌에 반영한 것으로) */
    private AuthResponse player(String nickname, boolean open, double mmr, int rated) {
        AuthResponse signed = AuthTestSupport.signup(auth, mail, "랭커", "rank-" + UUID.randomUUID() + "@example.com");
        AuthAccount account = accounts.findById(signed.user().id()).orElseThrow();
        account.changeNickname(nickname, nickname.toLowerCase());
        account.changeRankingPublic(open);
        accounts.saveAndFlush(account);
        UserRating r = new UserRating(account.getId(), 1500, ratings.currentSeason(), Instant.now());
        for (int i = 0; i < rated; i++) r.apply(mmr, Instant.now());
        userRatings.saveAndFlush(r);
        return signed;
    }

    /** 모든 쪽의 줄을 모아 entries 하나로 (다른 테스트 데이터로 여러 쪽일 수 있다) */
    private JsonNode rankings(String token) throws Exception {
        JsonNode first = page(token, 0);
        ArrayNode all = json.createArrayNode();
        first.get("entries").forEach(all::add);
        for (int p = 1; p < first.get("totalPages").asInt(); p++) page(token, p).get("entries").forEach(all::add);
        ((ObjectNode) first).set("entries", all);
        return first;
    }

    private JsonNode page(String token, int page) throws Exception {
        String raw = mvc.perform(get("/api/rankings").param("size", "100").param("page", String.valueOf(page))
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(raw);
    }

    private static JsonNode entry(JsonNode body, String nickname) {
        for (JsonNode e : body.get("entries")) if (nickname.equals(e.get("nickname").asText())) return e;
        return null;
    }
}
