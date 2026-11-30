package com.pair.domain.attempt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.attempt.service.AttemptService;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/** 응시 화면 신호(POST /api/attempts/{id}/active)와 응시 조회의 지난 시간: 주인만, 방금 시작했으면 거의 0 */
class AttemptActiveTimeIntegrationTest extends BearerIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired AttemptService attempts;
    @Autowired TaskRepository tasks;

    @BeforeEach
    void seed() {
        TestTasks.seed(tasks);
    }

    @Test
    void ownerPingsAndSeesActiveElapsed() throws Exception {
        AuthResponse owner = signup();
        String id = attempts.startSelf(TestTasks.SELF_DEV, owner.user().id()).id();
        String bearer = "Bearer " + owner.token();

        String raw = mvc.perform(get("/api/attempts/" + id).header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(raw).get("elapsedSeconds").asLong()).isBetween(0L, 5L);
        mvc.perform(post("/api/attempts/" + id + "/active").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.elapsedSeconds").isNumber());
        mvc.perform(post("/api/attempts/" + id + "/active").header("Authorization", "Bearer " + signup().token()))
                .andExpect(status().isForbidden());
    }

    private AuthResponse signup() {
        return AuthTestSupport.signup(auth, mail, "Active", "active-" + UUID.randomUUID() + "@example.com");
    }
}
