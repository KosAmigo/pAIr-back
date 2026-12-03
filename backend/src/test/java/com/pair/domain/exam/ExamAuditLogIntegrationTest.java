package com.pair.domain.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.entity.ExamAuditLog;
import com.pair.domain.exam.repository.ExamAuditLogRepository;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.security.HeaderCurrentUserResolver;

/** 회차·대상자 변경 감사 기록: 각 행동 기록, 실패한 변경은 기록 없음, 다른 회사 기록은 조회 불가, 개인정보 없음 */
class ExamAuditLogIntegrationTest extends ExamIntegrationTest {

    private static final long COMPANY = 621, OTHER_COMPANY = 622;
    private static final long MANAGER = 51, OTHER_MANAGER = 52, PROCTOR = 53;
    private static final String SECRET_EMAIL = "secret-person@audit.test";
    private static final String SECRET_NAME = "비밀이름씨";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ExamAuditLogRepository logs;
    @Autowired com.pair.domain.task.repository.TaskRepository taskRecords;
    @Autowired com.pair.domain.task.repository.TaskFileRepository taskFiles;
    @Autowired com.pair.domain.task.repository.TaskQuestionRepository taskQuestions;

    @BeforeEach
    void setUp() {
        com.pair.domain.task.TestTasks.seed(taskRecords, taskFiles, taskQuestions);
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, long user, String role, long company) {
        return b.header(HeaderCurrentUserResolver.USER_ID, user).header(HeaderCurrentUserResolver.ROLE, role)
                .header(HeaderCurrentUserResolver.COMPANY_ID, company);
    }

    private static MockHttpServletRequestBuilder mgr(MockHttpServletRequestBuilder b) {
        return as(b, MANAGER, "MANAGER", COMPANY);
    }

    private static String sessionBody(String title, Instant start, Instant end) {
        return """
                {"title": "%s", "startsAt": "%s", "endsAt": "%s", "proctoring": true, "taskIds": ["order-deadlock-live"]}
                """.formatted(title, start, end);
    }

    private long createSession(String title) throws Exception {
        Instant start = Instant.now().plusSeconds(3600);
        String res = mvc.perform(mgr(post("/api/console/sessions")).contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(title, start, start.plusSeconds(3600))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(res).path("id").asLong();
    }

    private long addParticipant(long session) throws Exception {
        mvc.perform(mgr(post("/api/console/sessions/" + session + "/participants")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"participants\":[{\"name\":\"" + SECRET_NAME + "\",\"email\":\"" + SECRET_EMAIL + "\"}]}"))
                .andExpect(status().isOk());
        String detail = mvc.perform(mgr(get("/api/console/sessions/" + session))).andReturn().getResponse().getContentAsString();
        return json.readTree(detail).path("participants").get(0).path("id").asLong();
    }

    private List<ExamAuditLog> logsOf(long session) {
        return logs.findBySessionIdOrderByIdAsc(session);
    }

    private List<ExamAuditLog.Action> actionsOf(long session) {
        return logsOf(session).stream().map(ExamAuditLog::getAction).toList();
    }

    @Test
    void 회차_생성_수정_취소와_대상자_변경이_모두_기록된다() throws Exception {
        long s = createSession("감사 회차");
        long p = addParticipant(s);
        Instant start = Instant.now().plusSeconds(7200);
        mvc.perform(mgr(put("/api/console/sessions/" + s)).contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody("바뀐 제목", start, start.plusSeconds(3600))))
                .andExpect(status().isOk());
        mvc.perform(mgr(post("/api/console/sessions/" + s + "/participants/" + p + "/invite"))).andExpect(status().isAccepted());
        mvc.perform(mgr(delete("/api/console/sessions/" + s + "/participants/" + p))).andExpect(status().isNoContent());
        mvc.perform(mgr(post("/api/console/sessions/" + s + "/cancel"))).andExpect(status().isOk());

        assertThat(actionsOf(s)).containsExactly(ExamAuditLog.Action.SESSION_CREATED, ExamAuditLog.Action.PARTICIPANTS_ADDED,
                ExamAuditLog.Action.SESSION_UPDATED, ExamAuditLog.Action.INVITE_RESENT, ExamAuditLog.Action.PARTICIPANT_REMOVED,
                ExamAuditLog.Action.SESSION_CANCELED);
        ExamAuditLog created = logsOf(s).getFirst();
        assertThat(created.getActorId()).isEqualTo(MANAGER);
        assertThat(created.getActorRole()).isEqualTo("MANAGER");
        assertThat(created.getCompanyId()).isEqualTo(COMPANY);
        assertThat(created.getCreatedAt()).isNotNull();
        ExamAuditLog added = logsOf(s).get(1);
        assertThat(json.readTree(added.getSummary()).path("added").asInt()).isEqualTo(1);
        ExamAuditLog updated = logsOf(s).get(2);
        JsonNode changes = json.readTree(updated.getSummary()).path("changes");
        assertThat(changes.path("title").path("after").asText()).isEqualTo("바뀐 제목");
        assertThat(changes.has("startsAt")).isTrue();
        assertThat(logsOf(s).get(3).getParticipantId()).isEqualTo(p);
        assertThat(logsOf(s).get(4).getParticipantId()).isEqualTo(p);
    }

    @Test
    void 기록에는_이름과_이메일이_들어가지_않는다() throws Exception {
        long s = createSession("개인정보 회차");
        long p = addParticipant(s);
        mvc.perform(mgr(delete("/api/console/sessions/" + s + "/participants/" + p))).andExpect(status().isNoContent());

        String all = mvc.perform(mgr(get("/api/console/sessions/" + s + "/audit-logs"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(all).doesNotContain(SECRET_EMAIL).doesNotContain(SECRET_NAME);
        assertThat(logsOf(s)).allSatisfy(l -> assertThat(l.getSummary()).doesNotContain(SECRET_EMAIL).doesNotContain(SECRET_NAME));
    }

    @Test
    void 실패한_변경은_기록되지_않는다() throws Exception {
        long s = createSession("실패 회차");
        int before = logsOf(s).size();
        Instant start = Instant.now().plusSeconds(7200);

        // 종료가 시작보다 빠른 수정, 없는 대상자 삭제·초대, 두 번째 취소
        mvc.perform(mgr(put("/api/console/sessions/" + s)).contentType(MediaType.APPLICATION_JSON)
                .content(sessionBody("나쁜 수정", start, start.minusSeconds(60)))).andExpect(status().is4xxClientError());
        mvc.perform(mgr(delete("/api/console/sessions/" + s + "/participants/999999"))).andExpect(status().is4xxClientError());
        mvc.perform(mgr(post("/api/console/sessions/" + s + "/participants/999999/invite"))).andExpect(status().is4xxClientError());
        mvc.perform(mgr(post("/api/console/sessions/" + s + "/cancel"))).andExpect(status().isOk());
        mvc.perform(mgr(post("/api/console/sessions/" + s + "/cancel"))).andExpect(status().is4xxClientError());

        assertThat(logsOf(s)).hasSize(before + 1);
        assertThat(actionsOf(s).getLast()).isEqualTo(ExamAuditLog.Action.SESSION_CANCELED);
    }

    @Test
    void 아무것도_안_바뀐_조회와_미리보기는_기록하지_않는다() throws Exception {
        long s = createSession("조회 회차");
        int before = logsOf(s).size();
        mvc.perform(mgr(get("/api/console/sessions/" + s))).andExpect(status().isOk());
        mvc.perform(mgr(get("/api/console/sessions"))).andExpect(status().isOk());
        assertThat(logsOf(s)).hasSize(before);
    }

    @Test
    void 회차별_조회는_최신순_페이지로_준다() throws Exception {
        long s = createSession("페이지 회차");
        addParticipant(s);
        String res = mvc.perform(mgr(get("/api/console/sessions/" + s + "/audit-logs?page=0&size=1")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode body = json.readTree(res);
        assertThat(body.path("totalElements").asInt()).isEqualTo(2);
        assertThat(body.path("content")).hasSize(1);
        assertThat(body.path("content").get(0).path("action").asText()).isEqualTo("PARTICIPANTS_ADDED");
    }

    @Test
    void 회사별_조회는_내_회사_기록만_준다() throws Exception {
        long mine = createSession("내 회차");
        long theirs;
        Instant start = Instant.now().plusSeconds(3600);
        String res = mvc.perform(as(post("/api/console/sessions"), OTHER_MANAGER, "MANAGER", OTHER_COMPANY)
                        .contentType(MediaType.APPLICATION_JSON).content(sessionBody("남의 회차", start, start.plusSeconds(3600))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        theirs = json.readTree(res).path("id").asLong();

        String list = mvc.perform(mgr(get("/api/console/audit-logs"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(list).contains("\"sessionId\":" + mine).doesNotContain("\"sessionId\":" + theirs);
        // 매니저가 companyId 를 남의 회사로 넣어도 내 회사만 나온다
        String forged = mvc.perform(mgr(get("/api/console/audit-logs?companyId=" + OTHER_COMPANY))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(forged).doesNotContain("\"sessionId\":" + theirs);
    }

    @Test
    void 다른_회사_회차의_기록은_조회할_수_없다() throws Exception {
        long mine = createSession("내 회차2");
        mvc.perform(as(get("/api/console/sessions/" + mine + "/audit-logs"), OTHER_MANAGER, "MANAGER", OTHER_COMPANY))
                .andExpect(status().isNotFound());
    }

    @Test
    void 감독관은_감사_기록을_볼_수_없고_관리자는_회사를_골라_본다() throws Exception {
        long s = createSession("권한 회차");
        mvc.perform(as(get("/api/console/sessions/" + s + "/audit-logs"), PROCTOR, "PROCTOR", COMPANY)).andExpect(status().isForbidden());
        mvc.perform(as(get("/api/console/audit-logs"), PROCTOR, "PROCTOR", COMPANY)).andExpect(status().isForbidden());
        mvc.perform(as(get("/api/console/sessions/" + s + "/audit-logs"), 1, "USER", COMPANY)).andExpect(status().isForbidden());

        String admin = mvc.perform(as(get("/api/console/audit-logs?companyId=" + COMPANY), 1, "ADMIN", COMPANY))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(admin).contains("\"sessionId\":" + s);
        mvc.perform(as(get("/api/console/audit-logs"), 1, "ADMIN", COMPANY)).andExpect(status().isBadRequest());
        mvc.perform(as(get("/api/console/sessions/" + s + "/audit-logs"), 1, "ADMIN", COMPANY)).andExpect(status().isOk());
    }

    @Test
    void 감사_기록을_지우거나_고치는_API는_없다() throws Exception {
        long s = createSession("불변 회차");
        for (String path : List.of("/api/console/audit-logs", "/api/console/audit-logs/1", "/api/console/sessions/" + s + "/audit-logs",
                "/api/console/sessions/" + s + "/audit-logs/1")) {
            for (MockHttpServletRequestBuilder b : List.of(delete(path), put(path), post(path))) {
                int code = mvc.perform(mgr(b).contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn().getResponse().getStatus();
                assertThat(code).as(path).isIn(404, 405);
            }
        }
        assertThat(ExamAuditLogRepository.class.getMethods()).extracting(java.lang.reflect.Method::getName)
                .noneMatch(n -> n.startsWith("delete") || n.equals("deleteAll"));
    }
}
