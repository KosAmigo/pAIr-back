package com.pair.domain.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.dto.LoginRequest;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.rating.entity.RatingEvent;
import com.pair.domain.rating.repository.RatingEventRepository;
import com.pair.domain.rating.repository.UserRatingRepository;
import com.pair.domain.rating.service.RatingService;
import com.pair.domain.rating.service.RatingService.Outcome;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.global.security.CurrentUser;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 자가진단 MMR: 첫 응시만 반영(재응시·복기 분기·관리자 제외), 같은 응시 중복 방지, 과제 목록의 평균 점수·사람 수, 관리자 다시 계산.
 * 테스트들이 같은 H2 를 쓰므로 과제 숫자는 전후 차이로 본다.
 */
class RatingIntegrationTest extends BearerIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired AuthAccountRepository accounts;
    @Autowired AttemptRepository attempts;
    @Autowired AttemptReportRepository reports;
    @Autowired TaskRepository tasks;
    @Autowired RatingService ratings;
    @Autowired RatingEventRepository events;
    @Autowired UserRatingRepository userRatings;

    @BeforeEach
    void seed() {
        TestTasks.seed(tasks);
    }

    @Test
    void onlyTheFirstSelfAttemptPerTaskMovesMmr() throws Exception {
        AuthResponse signed = signup();
        long userId = signed.user().id();
        JsonNode before = taskRow(signed.token());

        long first = scoredAttempt(userId, 1L, 80, Instant.now().minusSeconds(300), null);
        assertThat(ratings.applyScored(first)).isEqualTo(Outcome.APPLIED);
        assertThat(ratings.applyScored(first)).isEqualTo(Outcome.ALREADY);

        long retake = scoredAttempt(userId, 1L, 100, Instant.now().minusSeconds(200), null);
        long fork = scoredAttempt(userId, 1L, 100, Instant.now().minusSeconds(100), 999L);
        assertThat(ratings.applyScored(retake)).isEqualTo(Outcome.NOT_ELIGIBLE);
        assertThat(ratings.applyScored(fork)).isEqualTo(Outcome.NOT_ELIGIBLE);

        RatingEvent e = events.findByUserIdOrderByScoredAtAscIdAsc(userId).getFirst();
        assertThat(events.findByUserIdOrderByScoredAtAscIdAsc(userId)).hasSize(1);
        assertThat(e.getType()).isEqualTo(RatingEvent.Type.FIRST_ATTEMPT);
        assertThat(e.getK()).isEqualTo(120); // 배치 중
        assertThat(e.getUserMmrBefore()).isEqualTo(1500);
        // 실제 점수(0.8)가 기대 점수보다 높으면 오른다
        assertThat(e.getUserMmrAfter() - e.getUserMmrBefore()).isEqualTo(120 * (0.8 - e.getExpected()), org.assertj.core.data.Offset.offset(1e-9));
        assertThat(userRatings.findById(userId)).get().satisfies(u -> {
            assertThat(u.getRatedCount()).isEqualTo(1);
            assertThat(u.getMmr()).isEqualTo(e.getUserMmrAfter());
        });

        // 과제 목록: 사람 수가 1 늘고 평균 점수가 생긴다(과제 MMR 은 내보내지 않는다)
        JsonNode after = taskRow(signed.token());
        assertThat(after.get("people").asInt() - before.get("people").asInt()).isEqualTo(1);
        assertThat(after.get("averageScore").isNumber()).isTrue();
        assertThat(after.has("rating")).isFalse();
    }

    @Test
    void firstAttemptIsFixedEvenIfAnotherAttemptIsScoredFirst() {
        long userId = signup().user().id();
        // 먼저 시작했지만 채점이 아직인 응시가 있으면, 나중 응시는 첫 응시가 아니다
        long first = attempts.saveAndFlush(Attempt.self(userId, 2L, "m", Instant.now().minusSeconds(600))).getId();
        long later = scoredAttempt(userId, 2L, 90, Instant.now().minusSeconds(300), null);
        assertThat(ratings.applyScored(later)).isEqualTo(Outcome.NOT_ELIGIBLE);
        reports.saveAndFlush(new AttemptReport(first, report(50), Instant.now()));
        assertThat(ratings.applyScored(first)).isEqualTo(Outcome.APPLIED);
    }

    @Test
    void adminsAndOldReportsAreNotRated() {
        AuthResponse signed = signup();
        long adminId = signed.user().id();
        AuthAccount account = accounts.findById(adminId).orElseThrow();
        account.changeRole(CurrentUser.Role.ADMIN);
        accounts.saveAndFlush(account);
        assertThat(ratings.applyScored(scoredAttempt(adminId, 1L, 90, Instant.now(), null))).isEqualTo(Outcome.NOT_ELIGIBLE);

        long userId = signup().user().id();
        long old = attempts.saveAndFlush(Attempt.self(userId, 1L, "m", Instant.now())).getId();
        reports.saveAndFlush(new AttemptReport(old, "{\"total\":80,\"max\":100}", Instant.now())); // 버전 없음(구버전)
        assertThat(ratings.applyScored(old)).isEqualTo(Outcome.NOT_ELIGIBLE);
    }

    @Test
    void onlyAdminsCanRebuildAndRebuildReplaysHistory() throws Exception {
        long userId = signup().user().id();
        long first = scoredAttempt(userId, 1L, 70, Instant.now().minusSeconds(100), null);

        mvc.perform(post("/api/admin/ratings/rebuild").header("Authorization", "Bearer " + signup().token()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/ratings/rebuild").header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").isNumber());

        // 훅을 거치지 않은 응시도 다시 계산으로 반영된다
        assertThat(events.findByUserIdOrderByScoredAtAscIdAsc(userId)).singleElement()
                .satisfies(e -> assertThat(e.getAttemptId()).isEqualTo(first));
        assertThat(ratings.applyScored(first)).isEqualTo(Outcome.ALREADY);
    }

    @Test
    void reportCardShowsMmrChangeOrWhyNot() throws Exception {
        AuthResponse signed = signup();
        long userId = signed.user().id();
        long first = scoredAttempt(userId, 1L, 80, Instant.now().minusSeconds(300), null);
        assertThat(ratings.change(first).status()).isEqualTo("PENDING");   // 채점은 끝났지만 아직 반영 전
        ratings.applyScored(first);
        long retake = scoredAttempt(userId, 1L, 90, Instant.now().minusSeconds(200), null);
        long fork = scoredAttempt(userId, 1L, 95, Instant.now().minusSeconds(100), 999L);

        String bearer = "Bearer " + signed.token();
        mvc.perform(get("/api/attempts/" + first + "/rating").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.score").value(80.0))
                .andExpect(jsonPath("$.before").value(1500))
                .andExpect(jsonPath("$.placementCount").value(1))
                .andExpect(jsonPath("$.placementNeeded").value(5));
        var applied = ratings.change(first);
        assertThat(applied.delta()).isEqualTo(applied.after() - applied.before());
        // 오르내림은 실제 점수와 기대 점수의 차이로 정해진다. 과제 MMR(기대 점수)은 다른 테스트가 같은 H2 에서 과제 1번을 채점해 바꿔 놓을 수 있어
        // "80점이면 오른다"를 고정으로 보지 않고, 응답에 담긴 기대 점수와 방향이 맞는지 본다(2026-12-01 전체 테스트 순서에 따라 -15 로 실패)
        double gap = applied.score() - applied.expected();
        if (Math.abs(gap) >= 1) assertThat(Integer.signum(applied.delta())).isEqualTo((int) Math.signum(gap));
        assertThat(ratings.change(retake).status()).isEqualTo("RETAKE");
        assertThat(ratings.change(fork).status()).isEqualTo("REVIEW");

        // 남의 응시는 볼 수 없다(응시 주인 검사)
        mvc.perform(get("/api/attempts/" + first + "/rating").header("Authorization", "Bearer " + signup().token()))
                .andExpect(status().isForbidden());
    }

    private long scoredAttempt(long userId, long taskId, int total, Instant startedAt, Long forkedFrom) {
        Attempt a = forkedFrom == null ? Attempt.self(userId, taskId, "m", startedAt) : Attempt.forkedSelf(userId, taskId, "m", forkedFrom, startedAt);
        long id = attempts.saveAndFlush(a).getId();
        reports.saveAndFlush(new AttemptReport(id, report(total), Instant.now()));
        return id;
    }

    private static String report(int total) {
        return "{\"version\":2,\"total\":" + total + ",\"max\":100,\"items\":[]}";
    }

    private JsonNode taskRow(String token) throws Exception {
        String body = mvc.perform(get("/api/tasks").header("Authorization", "Bearer " + token)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        for (JsonNode n : json.readTree(body)) if (TestTasks.SELF_DEV.equals(n.get("id").asText())) return n;
        throw new AssertionError("과제 없음: " + TestTasks.SELF_DEV);
    }

    private AuthResponse signup() {
        return AuthTestSupport.signup(auth, mail, "Rating", "rating-" + UUID.randomUUID() + "@example.com");
    }

    private String adminToken() {
        AuthResponse signed = signup();
        AuthAccount account = accounts.findById(signed.user().id()).orElseThrow();
        account.changeRole(CurrentUser.Role.ADMIN);
        accounts.saveAndFlush(account);
        return auth.login(new LoginRequest(account.getEmail(), "password123")).token();
    }
}
