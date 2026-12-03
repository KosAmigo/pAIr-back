package com.pair.domain.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.pair.domain.notification.repository.NotificationRepository;
import com.pair.domain.notification.service.NotificationService;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.security.HeaderCurrentUserResolver;

/** 앱 안 알림 API: 본인 것만 보고 읽는다, 안 읽은 수, 중복 방지(dedupe)와 새로 만들기 */
class NotificationIntegrationTest extends ExamIntegrationTest {
    static final long ME = 9101L;
    static final long OTHER = 9102L;

    @Autowired MockMvc mvc;
    @Autowired NotificationService service;
    @Autowired NotificationRepository records;

    @BeforeEach
    void clean() {
        records.deleteAll();
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, long userId) {
        return b.header(HeaderCurrentUserResolver.USER_ID, userId).header(HeaderCurrentUserResolver.ROLE, "MANAGER")
                .header(HeaderCurrentUserResolver.COMPANY_ID, 811);
    }

    @Test
    @DisplayName("목록은 본인 알림만 최신순으로, 안 읽은 수와 함께 준다")
    void listOwnOnly() throws Exception {
        service.createForUsers(List.of(ME), "T", "첫째", "본문1", "/console/sessions/1", null);
        service.createForUsers(List.of(ME), "T", "둘째", "본문2", "/console/sessions/2", null);
        service.createForUsers(List.of(OTHER), "T", "남의 것", "본문3", null, null);
        mvc.perform(as(get("/api/notifications"), ME)).andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(2))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].title").value("둘째"))
                .andExpect(jsonPath("$.items[0].link").value("/console/sessions/2"))
                .andExpect(jsonPath("$.items[0].readAt").doesNotExist());
    }

    @Test
    @DisplayName("한 건 읽음: 안 읽은 수가 줄고, 다시 불러도 오류 없이 그대로다")
    void readOne() throws Exception {
        service.createForUsers(List.of(ME), "T", "a", "b", null, null);
        service.createForUsers(List.of(ME), "T", "c", "d", null, null);
        long id = records.findAll().getFirst().getId();
        mvc.perform(as(post("/api/notifications/" + id + "/read"), ME)).andExpect(status().isNoContent());
        mvc.perform(as(post("/api/notifications/" + id + "/read"), ME)).andExpect(status().isNoContent());
        mvc.perform(as(get("/api/notifications"), ME)).andExpect(jsonPath("$.unreadCount").value(1));
    }

    @Test
    @DisplayName("다른 사람의 알림이나 없는 알림은 404 이고 상대의 읽음 상태는 바뀌지 않는다")
    void otherUsersNotification() throws Exception {
        service.createForUsers(List.of(OTHER), "T", "남의 것", "b", null, null);
        long id = records.findAll().getFirst().getId();
        mvc.perform(as(post("/api/notifications/" + id + "/read"), ME)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
        mvc.perform(as(post("/api/notifications/987654321/read"), ME)).andExpect(status().isNotFound());
        assertThat(records.findById(id).orElseThrow().isRead()).isFalse();
    }

    @Test
    @DisplayName("모두 읽음은 내 알림만 읽음으로 바꾼다")
    void readAll() throws Exception {
        service.createForUsers(List.of(ME, OTHER), "T", "a", "b", null, null);
        service.createForUsers(List.of(ME), "T", "c", "d", null, null);
        mvc.perform(as(post("/api/notifications/read-all"), ME)).andExpect(status().isNoContent());
        mvc.perform(as(get("/api/notifications"), ME)).andExpect(jsonPath("$.unreadCount").value(0));
        mvc.perform(as(get("/api/notifications"), OTHER)).andExpect(jsonPath("$.unreadCount").value(1));
    }

    @Test
    @DisplayName("목록은 최근 20개까지만 담고 안 읽은 수는 전체를 센다")
    void listLimit() throws Exception {
        for (int i = 0; i < 25; i++) service.createForUsers(List.of(ME), "T", "n" + i, "b", null, null);
        mvc.perform(as(get("/api/notifications"), ME)).andExpect(jsonPath("$.items.length()").value(20))
                .andExpect(jsonPath("$.unreadCount").value(25));
    }

    @Test
    @DisplayName("같은 dedupe 키는 사용자마다 한 번만 만들고, 키가 없으면 매번 새로 만든다")
    void dedupe() {
        assertThat(service.createForUsers(List.of(ME, OTHER), "T", "a", "b", null, "k1")).isEqualTo(2);
        assertThat(service.createForUsers(List.of(ME, OTHER), "T", "a", "b", null, "k1")).isZero();
        assertThat(service.createForUsers(List.of(ME, 9103L), "T", "a", "b", null, "k1")).isEqualTo(1);
        assertThat(service.createForUsers(List.of(ME), "T", "a", "b", null, null)).isEqualTo(1);
        assertThat(service.createForUsers(List.of(ME), "T", "a", "b", null, null)).isEqualTo(1);
        assertThat(records.count()).isEqualTo(5);
    }
}
