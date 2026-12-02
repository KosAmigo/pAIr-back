package com.pair.domain.taskstar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.domain.taskstar.repository.TaskStarRepository;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.global.security.CurrentUser;

/**
 * 과제 별점: 채점까지 끝낸 내 자가진단 응시에서만 주고(복기 분기·남의 응시·관리자 제외), 다시 주면 고치고,
 * 카드 평균은 3개 이상일 때만 나오며, 팝업은 점수 구간 5개별 평균을 돌려준다.
 * 같은 H2 를 쓰는 테스트가 있어도 별점 표는 이 클래스만 쓰므로 시작할 때 비운다.
 */
class TaskStarIntegrationTest extends BearerIntegrationTest {

    private static final long TASK = 2L; // 신규 저가 요금제 출시 기획안(자가진단)

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired AuthAccountRepository accounts;
    @Autowired AttemptRepository attempts;
    @Autowired AttemptReportRepository reports;
    @Autowired TaskRepository tasks;
    @Autowired TaskStarRepository stars;

    @BeforeEach
    void seed() {
        TestTasks.seed(tasks);
        stars.deleteAll();
    }

    @Test
    void ratableOnlyAfterScoring_andRatingAgainChangesTheSameStar() throws Exception {
        AuthResponse me = signup();
        long userId = me.user().id();
        long pending = attempt(userId, 80, false, null);
        assertThat(state(me, pending).get("status").asText()).isEqualTo("PENDING");
        rate(me, pending, 4).andExpect(status().is4xxClientError());

        long done = attempt(userId, 80, true, null);
        assertThat(state(me, done).get("status").asText()).isEqualTo("RATABLE");
        rate(me, done, 4).andExpect(status().isOk()).andExpect(jsonPath("$.myStars").value(4));
        assertThat(state(me, done).get("myStars").asInt()).isEqualTo(4);

        // 다른 응시로 다시 주면 하나만 남고 별점·응시·점수가 바뀐다
        long retake = attempt(userId, 30, true, null);
        rate(me, retake, 2).andExpect(status().isOk()).andExpect(jsonPath("$.myStars").value(2));
        assertThat(stars.findAll().stream().filter(s -> s.getId().getUserId() == userId)).hasSize(1)
                .allSatisfy(s -> {
                    assertThat(s.getStars()).isEqualTo(2);
                    assertThat(s.getAttemptId()).isEqualTo(retake);
                    assertThat(s.getScore()).isEqualTo(30);
                });
        // 다른 응시 화면에서도 내가 준 별점이 보인다
        assertThat(state(me, done).get("myStars").asInt()).isEqualTo(2);
    }

    @Test
    void rejectsBadValuesAndIneligibleAttempts() throws Exception {
        AuthResponse me = signup();
        long done = attempt(me.user().id(), 70, true, null);
        rate(me, done, 0).andExpect(status().isBadRequest());
        rate(me, done, 6).andExpect(status().isBadRequest());

        long fork = attempt(me.user().id(), 70, true, 999L);
        assertThat(state(me, fork).get("status").asText()).isEqualTo("NOT_ELIGIBLE");
        rate(me, fork, 3).andExpect(status().is4xxClientError());

        // 남의 응시에는 별점을 줄 수 없다(응시 주인 검사)
        rate(signup(), done, 5).andExpect(status().isForbidden());

        // 관리자는 대상이 아니다
        AuthResponse admin = signup();
        AuthAccount account = accounts.findById(admin.user().id()).orElseThrow();
        account.changeRole(CurrentUser.Role.ADMIN);
        accounts.saveAndFlush(account);
        long adminAttempt = attempt(admin.user().id(), 90, true, null);
        assertThat(stars.count()).isZero();
        rate(login(account), adminAttempt, 5).andExpect(status().is4xxClientError());
        assertThat(stars.count()).isZero();
    }

    @Test
    void cardAverageAppearsOnlyFromThreeStars_andPopupSplitsByScoreBucket() throws Exception {
        AuthResponse viewer = signup();
        // 점수, 별점
        int[][] given = {{10, 1}, {25, 2}, {25, 3}, {90, 5}, {100, 4}};
        for (int i = 0; i < given.length; i++) {
            AuthResponse u = signup();
            rate(u, attempt(u.user().id(), given[i][0], true, null), given[i][1]).andExpect(status().isOk());
            JsonNode row = taskRow(viewer);
            int n = i + 1;
            assertThat(row.get("starCount").asInt()).isEqualTo(n);
            if (n < 3) assertThat(row.get("averageStars").isNull()).isTrue();
            else assertThat(row.get("averageStars").isNumber()).isTrue();
        }
        assertThat(taskRow(viewer).get("averageStars").asDouble()).isEqualTo(3.0); // (1+2+3+5+4)/5

        JsonNode popup = json.readTree(mvc.perform(get("/api/tasks/" + TestTasks.SELF_BIZ + "/stars").header("Authorization", "Bearer " + viewer.token()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(popup.get("count").asInt()).isEqualTo(5);
        assertThat(popup.get("average").asDouble()).isEqualTo(3.0);
        JsonNode b = popup.get("buckets");
        assertThat(b).hasSize(5);
        assertThat(b.get(0).get("from").asInt()).isZero();
        assertThat(b.get(0).get("to").asInt()).isEqualTo(19);
        assertThat(b.get(4).get("from").asInt()).isEqualTo(80);
        assertThat(b.get(4).get("to").asInt()).isEqualTo(100);
        assertThat(b.get(0).get("count").asInt()).isEqualTo(1);
        assertThat(b.get(0).get("average").asDouble()).isEqualTo(1.0);
        assertThat(b.get(1).get("count").asInt()).isEqualTo(2);
        assertThat(b.get(1).get("average").asDouble()).isEqualTo(2.5);
        assertThat(b.get(2).get("count").asInt()).isZero();
        assertThat(b.get(2).get("average").isNull()).isTrue();
        assertThat(b.get(3).get("count").asInt()).isZero();
        assertThat(b.get(4).get("count").asInt()).isEqualTo(2);
        assertThat(b.get(4).get("average").asDouble()).isEqualTo(4.5);
    }

    @Test
    void popupWorksWithoutAnyStar_andUnknownTaskIsNotFound() throws Exception {
        AuthResponse viewer = signup();
        mvc.perform(get("/api/tasks/" + TestTasks.SELF_BIZ + "/stars").header("Authorization", "Bearer " + viewer.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(0)).andExpect(jsonPath("$.average").doesNotExist())
                .andExpect(jsonPath("$.buckets.length()").value(5));
        mvc.perform(get("/api/tasks/no-such-task/stars").header("Authorization", "Bearer " + viewer.token())).andExpect(status().isNotFound());
        mvc.perform(get("/api/tasks/" + TestTasks.LIVE_BIZ + "/stars").header("Authorization", "Bearer " + viewer.token())).andExpect(status().isNotFound());
    }

    private long attempt(long userId, int total, boolean done, Long forkedFrom) {
        Instant t = Instant.now().minusSeconds(60);
        Attempt a = forkedFrom == null ? Attempt.self(userId, TASK, "m", t) : Attempt.forkedSelf(userId, TASK, "m", forkedFrom, t);
        if (done) a.sync(AttemptStateDto.Status.DONE, t, t);
        long id = attempts.saveAndFlush(a).getId();
        reports.saveAndFlush(new AttemptReport(id, "{\"version\":2,\"total\":" + total + ",\"max\":100,\"items\":[]}", Instant.now()));
        return id;
    }

    private JsonNode state(AuthResponse who, long attemptId) throws Exception {
        return json.readTree(mvc.perform(get("/api/attempts/" + attemptId + "/stars").header("Authorization", "Bearer " + who.token()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private org.springframework.test.web.servlet.ResultActions rate(AuthResponse who, long attemptId, int value) throws Exception {
        return mvc.perform(post("/api/attempts/" + attemptId + "/stars").header("Authorization", "Bearer " + who.token())
                .contentType(MediaType.APPLICATION_JSON).content("{\"stars\":" + value + "}"));
    }

    private JsonNode taskRow(AuthResponse who) throws Exception {
        String body = mvc.perform(get("/api/tasks").header("Authorization", "Bearer " + who.token())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        for (JsonNode n : json.readTree(body)) if (TestTasks.SELF_BIZ.equals(n.get("id").asText())) return n;
        throw new AssertionError("과제 없음: " + TestTasks.SELF_BIZ);
    }

    private AuthResponse login(AuthAccount account) {
        return auth.login(new com.pair.domain.auth.dto.LoginRequest(account.getEmail(), "password123"));
    }

    private AuthResponse signup() {
        return AuthTestSupport.signup(auth, mail, "Star", "star-" + UUID.randomUUID() + "@example.com");
    }
}
