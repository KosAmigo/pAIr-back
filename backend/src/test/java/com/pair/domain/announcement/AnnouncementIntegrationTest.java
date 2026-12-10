package com.pair.domain.announcement;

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
import org.springframework.test.web.servlet.MvcResult;
import com.jayway.jsonpath.JsonPath;

import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.service.AuthService;
import com.pair.global.config.BearerIntegrationTest;

class AnnouncementIntegrationTest extends BearerIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired JdbcTemplate jdbc;

    private AuthResponse member;

    @BeforeEach
    void setUp() {
        jdbc.update("delete from service_announcements");
        member = AuthTestSupport.signup(auth, mail, "공지 회원", UUID.randomUUID() + "@example.com");
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("delete from service_announcements");
    }

    @Test
    void 관리자만_올리고_내리고_로그인_없이_지금_공지를_본다() throws Exception {
        String body = "{\"message\":\"추론 서버 점검 중입니다.\",\"level\":\"WARNING\"}";
        mvc.perform(post("/api/admin/announcements").header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        jdbc.update("update users set role = 'ADMIN' where user_id = ?", member.user().id());
        MvcResult created = mvc.perform(post("/api/admin/announcements").header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true)).andReturn();
        int id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");

        mvc.perform(get("/api/announcements"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].message").value("추론 서버 점검 중입니다."))
                .andExpect(jsonPath("$[0].level").value("WARNING"));

        mvc.perform(post("/api/admin/announcements/{id}/close", id).header("Authorization", "Bearer " + member.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
        mvc.perform(get("/api/announcements")).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/admin/announcements").header("Authorization", "Bearer " + member.token()))
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void 끝나는_시각이_지난_공지는_보이지_않고_빈_메시지와_없는_공지는_거절한다() throws Exception {
        jdbc.update("update users set role = 'ADMIN' where user_id = ?", member.user().id());
        jdbc.update("insert into service_announcements(message, level, created_by, created_at, ends_at) values ('지난 공지','INFO',?,?,?)",
                member.user().id(), java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(7200)),
                java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(3600)));
        mvc.perform(get("/api/announcements")).andExpect(jsonPath("$.length()").value(0));

        mvc.perform(post("/api/admin/announcements").header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"  \",\"level\":\"INFO\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/announcements/{id}/close", 999999).header("Authorization", "Bearer " + member.token()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ANNOUNCEMENT_NOT_FOUND"));
    }
}
