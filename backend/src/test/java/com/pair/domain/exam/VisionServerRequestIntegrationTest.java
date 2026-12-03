package com.pair.domain.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.exam.dto.VisionServerRequestResponse;
import com.pair.domain.exam.repository.VisionServerRequestRepository;
import com.pair.domain.exam.service.VisionServerRequestService;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.security.HeaderCurrentUserResolver;

/** 추론 서버 켜기 요청: 회차 생성 시 자동 생성, 취소·감독 해제·종료 시 제거, 준비됨이면 처리됨, ADMIN 전용 목록 */
class VisionServerRequestIntegrationTest extends ExamIntegrationTest {

    static final long COMPANY = 811L;
    /** 회차 생성자 번호. 공유 H2 에 다른 테스트가 만든 계정과 겹치면 알림 받는 사람이 늘어나므로 실제 계정이 없는 번호를 쓴다 */
    static final long CREATOR_ID = 9_000_004L;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired VisionServerRequestService requests;
    @Autowired VisionServerRequestRepository requestRecords;
    @Autowired ExamSessionRepository sessionRecords;
    @Autowired com.pair.domain.auth.repository.AuthAccountRepository accountRecords;
    @Autowired com.pair.domain.notification.repository.NotificationRepository notificationRecords;
    @Autowired com.pair.domain.exam.service.VisionReadyAppNoticeService appNotice;
    @Autowired com.pair.domain.task.repository.TaskRepository taskRecords;
    @Autowired com.pair.domain.task.repository.TaskFileRepository taskFiles;
    @Autowired com.pair.domain.task.repository.TaskQuestionRepository taskQuestions;

    @BeforeEach
    void seedTasks() {
        com.pair.domain.task.TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        requestRecords.deleteAll();
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, String role, Long company) {
        b.header(HeaderCurrentUserResolver.USER_ID, CREATOR_ID).header(HeaderCurrentUserResolver.ROLE, role);
        return company == null ? b : b.header(HeaderCurrentUserResolver.COMPANY_ID, company);
    }

    private String body(boolean serverVision, Instant start) {
        return """
                {"companyId": %d, "title": "감독 회차", "startsAt": "%s", "endsAt": "%s", "proctoring": true,
                 "taskIds": ["order-deadlock-live"], "serverVision": %s}
                """.formatted(COMPANY, start, start.plusSeconds(3600), serverVision);
    }

    private long create(boolean serverVision) throws Exception {
        String res = mvc.perform(as(post("/api/console/sessions"), "MANAGER", COMPANY).contentType(MediaType.APPLICATION_JSON)
                        .content(body(serverVision, Instant.now().plusSeconds(7200))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(res).path("id").asLong();
    }

    private String state(long id) throws Exception {
        String res = mvc.perform(as(get("/api/console/sessions/" + id + "/vision-server-request"), "MANAGER", COMPANY))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(res).path("state").asText();
    }

    @Test
    @DisplayName("서버 추론 감독 회차를 만들면 요청이 생기고, 감독이 아닌 회차는 생기지 않는다")
    void createdOnSessionCreate() throws Exception {
        long withVision = create(true);
        long without = create(false);

        assertThat(requestRecords.existsBySessionId(withVision)).isTrue();
        assertThat(requestRecords.existsBySessionId(without)).isFalse();
        assertThat(state(withVision)).isEqualTo("WAITING");
        assertThat(state(without)).isEqualTo("NONE");
    }

    @Test
    @DisplayName("관리자 목록에 기업·회차 이름·시작 시각이 나오고, 관리자가 아니면 403")
    void adminList() throws Exception {
        create(true);

        mvc.perform(as(get("/api/admin/vision-server/requests"), "ADMIN", null)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].sessionTitle").value("감독 회차")).andExpect(jsonPath("$[0].startsAt").isNotEmpty())
                .andExpect(jsonPath("$[0].handled").value(false));
        for (String role : List.of("MANAGER", "PROCTOR", "USER")) {
            mvc.perform(as(get("/api/admin/vision-server/requests"), role, COMPANY)).andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/admin/vision-server/requests")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("서버가 준비됨이 되면 대기 요청이 모두 처리됨으로 바뀐다")
    void markedHandledWhenReady() throws Exception {
        long a = create(true);
        long b = create(true);

        assertThat(requests.markAllHandled()).isGreaterThanOrEqualTo(2);

        assertThat(state(a)).isEqualTo("READY");
        assertThat(state(b)).isEqualTo("READY");
        assertThat(requests.hasPending()).isFalse();
        mvc.perform(as(get("/api/admin/vision-server/requests"), "ADMIN", null)).andExpect(jsonPath("$[0].handled").value(true));
    }

    @Test
    @DisplayName("관리자 알림 API: 서버가 준비됨이 아니면 409 VISION_SERVER_NOT_READY, 관리자가 아니면 403, 목록에는 notifiedAt")
    void notifyApi() throws Exception {
        long id = create(true);

        mvc.perform(as(get("/api/admin/vision-server/requests"), "ADMIN", null)).andExpect(jsonPath("$[0].notifiedAt").isEmpty());
        mvc.perform(as(post("/api/admin/vision-server/requests/" + id + "/notify"), "ADMIN", null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VISION_SERVER_NOT_READY"));
        mvc.perform(as(post("/api/admin/vision-server/requests/" + id + "/notify"), "MANAGER", COMPANY)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("회차 취소·감독 해제 시 요청이 빠지고, 다시 켜면 새로 생긴다")
    void removedOnCancelAndDisable() throws Exception {
        long canceled = create(true);
        long toggled = create(true);

        mvc.perform(as(post("/api/console/sessions/" + canceled + "/cancel"), "MANAGER", COMPANY)).andExpect(status().isOk());
        assertThat(requestRecords.existsBySessionId(canceled)).isFalse();

        Instant start = Instant.now().plusSeconds(7200);
        mvc.perform(as(put("/api/console/sessions/" + toggled), "MANAGER", COMPANY).contentType(MediaType.APPLICATION_JSON)
                .content(body(false, start))).andExpect(status().isOk());
        assertThat(requestRecords.existsBySessionId(toggled)).isFalse();
        mvc.perform(as(put("/api/console/sessions/" + toggled), "MANAGER", COMPANY).contentType(MediaType.APPLICATION_JSON)
                .content(body(true, start))).andExpect(status().isOk());
        assertThat(requestRecords.existsBySessionId(toggled)).isTrue();
    }

    @Test
    @DisplayName("시험 종료 시각이 지난 회차의 요청은 목록에서 빠지고 정리된다")
    void removedWhenEnded() {
        Instant past = Instant.now().minusSeconds(7200);
        ExamSession ended = new ExamSession(COMPANY, "지난 회차", past, past.plusSeconds(3600), true, List.of(1L), 4L, past);
        ended.changeServerVision(true);
        ExamSession saved = sessionRecords.save(ended);
        requests.sync(saved);
        assertThat(requestRecords.existsBySessionId(saved.getId())).isTrue();
        assertThat(requests.listForAdmin()).extracting(VisionServerRequestResponse::sessionId).doesNotContain(saved.getId());

        requests.purgeEnded();

        assertThat(requestRecords.existsBySessionId(saved.getId())).isFalse();
    }

    @Test
    @DisplayName("다른 회사 매니저는 대기 상태를 볼 수 없다 (404)")
    void otherCompanyNotFound() throws Exception {
        long id = create(true);
        mvc.perform(as(get("/api/console/sessions/" + id + "/vision-server-request"), "MANAGER", 999L)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("앱 알림: 그 회사의 매니저·감독관에게만, 자동은 회차당 한 번이고 다시 알리기는 새로 만든다")
    void appNoticeRecipientsAndDedupe() throws Exception {
        notificationRecords.deleteAll();
        var manager = accountRecords.save(new com.pair.domain.auth.entity.AuthAccount("notice-mgr@pair.test", "매니저", "x",
                com.pair.global.security.CurrentUser.Role.MANAGER, COMPANY));
        var proctor = accountRecords.save(new com.pair.domain.auth.entity.AuthAccount("notice-proc@pair.test", "감독관", "x",
                com.pair.global.security.CurrentUser.Role.PROCTOR, COMPANY));
        var otherCompany = accountRecords.save(new com.pair.domain.auth.entity.AuthAccount("notice-other@pair.test", "타사", "x",
                com.pair.global.security.CurrentUser.Role.MANAGER, COMPANY + 1));
        long id = create(true);

        assertThat(appNotice.notifySession(id, true)).isEqualTo(2);
        assertThat(appNotice.notifySession(id, true)).isZero();
        assertThat(notificationRecords.countByUserIdAndReadAtIsNull(manager.getId())).isEqualTo(1);
        assertThat(notificationRecords.countByUserIdAndReadAtIsNull(proctor.getId())).isEqualTo(1);
        assertThat(notificationRecords.countByUserIdAndReadAtIsNull(otherCompany.getId())).isZero();

        assertThat(appNotice.notifySession(id, false)).isEqualTo(2);
        assertThat(notificationRecords.countByUserIdAndReadAtIsNull(manager.getId())).isEqualTo(2);
        var latest = notificationRecords.findRecent(manager.getId(), org.springframework.data.domain.PageRequest.of(0, 1)).getFirst();
        assertThat(latest.getLink()).isEqualTo("/console/sessions/" + id);
        assertThat(latest.getBody()).contains("감독 회차");
    }
}
