package com.pair.domain.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.entity.AttemptReport;
import com.pair.domain.attempt.repository.AttemptReportRepository;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.attempt.service.AttemptService;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.rating.dto.TaskRecommendationResponse;
import com.pair.domain.rating.service.TaskRecommendationService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.global.security.CurrentUser;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/** 과제 추천: 새 회원은 처음 풀 과제(NEW), 풀던 응시는 이어서(RESUME), 다 풀면 다시 도전(RETRY), 일반 회원만 */
class TaskRecommendationIntegrationTest extends BearerIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired AuthAccountRepository accounts;
    @Autowired AttemptService attemptService;
    @Autowired AttemptRepository attempts;
    @Autowired AttemptReportRepository reports;
    @Autowired TaskRepository tasks;
    @Autowired TaskRecommendationService recommendations;

    @BeforeEach
    void seed() {
        TestTasks.seed(tasks);
    }

    @Test
    void newUserGetsUnstartedTasksAndResumeComesFirst() {
        long userId = signup().user().id();
        List<TaskRecommendationResponse> fresh = recommendations.recommend(userId, 10);
        assertThat(fresh).isNotEmpty().allSatisfy(r -> {
            assertThat(r.reason()).isEqualTo("NEW");
            assertThat(r.expectedScore()).isBetween(0.0, 100.0);
        });
        assertThat(fresh).extracting(TaskRecommendationResponse::taskId).contains(TestTasks.SELF_DEV);

        // 풀던 응시가 있으면 그 과제를 이어서 풀라고 맨 앞에, 처음 풀 과제 목록에서는 빠진다
        String attemptId = attemptService.startSelf(TestTasks.SELF_DEV, userId).id();
        List<TaskRecommendationResponse> withResume = recommendations.recommend(userId, 10);
        assertThat(withResume.getFirst().reason()).isEqualTo("RESUME");
        assertThat(withResume.getFirst().taskId()).isEqualTo(TestTasks.SELF_DEV);
        assertThat(withResume.getFirst().attemptId()).isEqualTo(attemptId);
        assertThat(withResume.stream().skip(1)).noneMatch(r -> r.taskId().equals(TestTasks.SELF_DEV));
    }

    @Test
    void whenEveryOpenTaskIsSolvedItSuggestsRetries() {
        long userId = signup().user().id();
        // 지금 공개된 자가진단 과제를 모두 풀고 채점까지 받은 것으로 만든다(다른 테스트가 더한 과제 포함)
        List<Task> open = tasks.findByUsageAndStatusInOrderByIdAsc(Task.Usage.SELF, List.of(Task.Status.OPEN));
        for (Task t : open) {
            Attempt a = Attempt.self(userId, t.getId(), "m", Instant.now().minusSeconds(600));
            a.sync(com.pair.domain.attempt.dto.AttemptStateDto.Status.DONE, Instant.now().minusSeconds(300), Instant.now().minusSeconds(200));
            long id = attempts.saveAndFlush(a).getId();
            reports.saveAndFlush(new AttemptReport(id, "{\"version\":2,\"total\":40,\"max\":100,\"items\":[]}", Instant.now()));
        }
        List<TaskRecommendationResponse> retry = recommendations.recommend(userId, 3);
        assertThat(retry).isNotEmpty().allSatisfy(r -> {
            assertThat(r.reason()).isEqualTo("RETRY");
            assertThat(r.bestScore()).isEqualTo(40.0);
        });
    }

    @Test
    void onlyRegularUsersGetRecommendations() throws Exception {
        AuthResponse user = signup();
        mvc.perform(get("/api/recommendations/tasks").header("Authorization", "Bearer " + user.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].reason").value("NEW"));

        AuthResponse adminSigned = signup();
        AuthAccount admin = accounts.findById(adminSigned.user().id()).orElseThrow();
        admin.changeRole(CurrentUser.Role.ADMIN);
        accounts.saveAndFlush(admin);
        String adminToken = auth.login(new com.pair.domain.auth.dto.LoginRequest(admin.getEmail(), "password123")).token();
        mvc.perform(get("/api/recommendations/tasks").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    private AuthResponse signup() {
        return AuthTestSupport.signup(auth, mail, "추천", "rec-" + UUID.randomUUID() + "@example.com");
    }
}
