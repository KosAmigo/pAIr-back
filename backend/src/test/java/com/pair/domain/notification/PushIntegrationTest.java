package com.pair.domain.notification;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.service.AuthService;
import com.pair.global.config.BearerIntegrationTest;

class PushIntegrationTest extends BearerIntegrationTest {
    private static final String ENDPOINT = "https://fcm.googleapis.com/fcm/send/integration-test";
    private static final String BODY = "{\"endpoint\":\"" + ENDPOINT + "\",\"keys\":{\"p256dh\":\"BKey\",\"auth\":\"aKey\"}}";

    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired JdbcTemplate jdbc;

    private AuthResponse member;

    @BeforeEach
    void setUp() {
        member = AuthTestSupport.signup(auth, mail, "푸시 회원", UUID.randomUUID() + "@example.com");
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("delete from push_subscriptions where endpoint = ?", ENDPOINT);
    }

    private int count() {
        return jdbc.queryForObject("select count(*) from push_subscriptions where endpoint = ?", Integer.class, ENDPOINT);
    }

    @Test
    void 로그인한_회원이_구독하고_해제한다() throws Exception {
        mvc.perform(post("/api/push/subscriptions").header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isNoContent());
        org.assertj.core.api.Assertions.assertThat(count()).isEqualTo(1);

        mvc.perform(post("/api/push/subscriptions/remove").header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"endpoint\":\"" + ENDPOINT + "\"}"))
                .andExpect(status().isNoContent());
        org.assertj.core.api.Assertions.assertThat(count()).isZero();
    }

    @Test
    void 알려지지_않은_주소와_로그인_없는_요청은_거절하고_키가_없으면_꺼진_상태로_답한다() throws Exception {
        mvc.perform(post("/api/push/subscriptions").header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"endpoint\":\"https://internal.example.com/x\",\"keys\":{\"p256dh\":\"k\",\"auth\":\"a\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PUSH_ENDPOINT_UNSUPPORTED"));

        mvc.perform(post("/api/push/subscriptions").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());

        mvc.perform(get("/api/push/config").header("Authorization", "Bearer " + member.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
    }
}
