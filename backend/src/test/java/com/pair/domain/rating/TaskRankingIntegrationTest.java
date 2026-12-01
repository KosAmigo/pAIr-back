package com.pair.domain.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.rating.service.RatingService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 과제별 최고점 랭킹: 사람마다 이번 시즌 최고점(재응시·복기 포함), 동점 공동 순위, 비공개는 목록에서 빠지고 내 기록만,
 * 지난 시즌 기록 제외, 로그인 필요. 같은 H2 를 나눠 쓰므로 내가 만든 닉네임만 찾아 본다.
 */
class TaskRankingIntegrationTest extends BearerIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired AuthAccountRepository accounts;
    @Autowired AttemptRepository attempts;
    @Autowired AttemptReportRepository reports;
    @Autowired TaskRepository tasks;
    @Autowired RatingService ratings;

    @BeforeEach
    void seed() {
        TestTasks.seed(tasks);
    }

    @Test
    void bestScorePerPersonWithRetakesAndReviews() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        Instant now = Instant.now();
        AuthResponse a = player("a" + tag, true);
        scored(a, 70, null, now.minusSeconds(300));
        scored(a, 90, null, now.minusSeconds(100));       // 재응시로 최고점 갱신
        AuthResponse b = player("b" + tag, true);
        scored(b, 90, null, now.minusSeconds(200));       // a 와 동점
        AuthResponse c = player("c" + tag, false);
        scored(c, 95, null, now.minusSeconds(150));       // 비공개
        AuthResponse d = player("d" + tag, true);
        scored(d, 85, 999L, now.minusSeconds(120));       // 복기 분기 점수도 들어간다
        AuthResponse e = player("e" + tag, true);
        scored(e, 100, null, ratings.seasonStartsAt(ratings.currentSeason()).minus(Duration.ofDays(1))); // 지난 시즌

        JsonNode body = ranking(a.token());
        JsonNode ea = Objects.requireNonNull(entry(body, "a" + tag));
        JsonNode eb = Objects.requireNonNull(entry(body, "b" + tag));
        assertThat(ea.get("best").asDouble()).isEqualTo(90.0);
        assertThat(ea.get("rank").asInt()).isEqualTo(eb.get("rank").asInt());   // 동점은 공동 순위
        assertThat(ea.get("me").asBoolean()).isTrue();
        assertThat(Objects.requireNonNull(entry(body, "d" + tag)).get("reviews").asInt()).isEqualTo(1);
        assertThat(entry(body, "c" + tag)).isNull();
        assertThat(entry(body, "e" + tag)).isNull();
        JsonNode me = body.get("me");
        assertThat(me.get("best").asDouble()).isEqualTo(90.0);
        assertThat(me.get("attempts").asInt()).isEqualTo(2);
        assertThat(me.get("rank").asInt()).isEqualTo(ea.get("rank").asInt());
        assertThat(body.get("title").asText()).isEqualTo("주문 처리 장애 원인 분석");

        JsonNode hidden = ranking(c.token()).get("me");
        assertThat(hidden.get("best").asDouble()).isEqualTo(95.0);
        assertThat(hidden.get("rank").isNull()).isTrue();
        assertThat(hidden.get("topPercent").isNumber()).isTrue();
    }

    @Test
    void unknownTaskAndLogin() throws Exception {
        AuthResponse a = player("x" + UUID.randomUUID().toString().substring(0, 6), true);
        mvc.perform(get("/api/tasks/no-such-task/ranking").header("Authorization", "Bearer " + a.token())).andExpect(status().isNotFound());
        mvc.perform(get("/api/tasks/" + TestTasks.SELF_DEV + "/ranking")).andExpect(status().isUnauthorized());
    }

    private AuthResponse player(String nickname, boolean open) {
        AuthResponse signed = AuthTestSupport.signup(auth, mail, "과제랭커", "task-rank-" + UUID.randomUUID() + "@example.com");
        AuthAccount account = accounts.findById(signed.user().id()).orElseThrow();
        account.changeNickname(nickname, nickname.toLowerCase());
        account.changeRankingPublic(open);
        accounts.saveAndFlush(account);
        return signed;
    }

    private void scored(AuthResponse who, int total, Long forkedFrom, Instant scoredAt) {
        long userId = who.user().id();
        Attempt a = forkedFrom == null ? Attempt.self(userId, 1L, "m", scoredAt.minusSeconds(3000))
                : Attempt.forkedSelf(userId, 1L, "m", forkedFrom, scoredAt.minusSeconds(3000));
        long id = attempts.saveAndFlush(a).getId();
        reports.saveAndFlush(new AttemptReport(id, "{\"version\":2,\"total\":" + total + ",\"max\":100,\"items\":[]}", scoredAt));
    }

    private JsonNode ranking(String token) throws Exception {
        JsonNode first = page(token, 0);
        ArrayNode all = json.createArrayNode();
        first.get("entries").forEach(all::add);
        for (int p = 1; p < first.get("totalPages").asInt(); p++) page(token, p).get("entries").forEach(all::add);
        ((ObjectNode) first).set("entries", all);
        return first;
    }

    private JsonNode page(String token, int page) throws Exception {
        String raw = mvc.perform(get("/api/tasks/" + TestTasks.SELF_DEV + "/ranking").param("size", "100").param("page", String.valueOf(page))
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(raw);
    }

    private static JsonNode entry(JsonNode body, String nickname) {
        for (JsonNode e : body.get("entries")) if (nickname.equals(e.get("nickname").asText())) return e;
        return null;
    }
}
