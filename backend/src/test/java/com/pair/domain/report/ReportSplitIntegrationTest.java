package com.pair.domain.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.exam.dto.ExamSessionRequest;
import com.pair.domain.exam.dto.SessionSummaryResponse;
import com.pair.domain.exam.service.ExamSessionService;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.global.security.AttemptOwnerInterceptor;
import com.pair.global.security.InviteTokenService;

/** 리포트 분리: 자가진단은 coaching, 실전은 evaluation(회사 분리), 실전 응시자 본인 요약은 회차 설정이 켜졌을 때만 */
class ReportSplitIntegrationTest extends BearerIntegrationTest {

    private static final long COMPANY = 41108L;
    private static final long OTHER_COMPANY = 41109L;

    @Autowired ExamSessionService examSessions;
    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired AttemptRegistryService registry;
    @Autowired AttemptStateRepository store;
    @Autowired ExamSessionRepository sessions;
    @Autowired ExamParticipantRepository participants;
    @Autowired TaskRepository tasks;
    @Autowired JdbcTemplate jdbc;

    ExamSession session;
    String invite;
    String liveId;

    @BeforeEach
    void setUp() {
        TestTasks.seed(tasks);
        Instant now = Instant.now();
        session = sessions.save(new ExamSession(COMPANY, "회차", now.minusSeconds(60), now.plusSeconds(3600), true, List.of(3L), 1L, now));
        invite = InviteTokenService.next();
        ExamParticipant mine = participant(invite);
        participant(InviteTokenService.next());
        liveId = registry.save(Attempt.live(mine.getId(), 3L, "test", now)).getId().toString();
        store.create(state(liveId), Map.of("src/A.java", "class A {}"));
        store.writeReport(liveId, report(true));
        store.save(store.load(liveId).withStatus(AttemptStateDto.Status.DONE));
    }

    private ExamParticipant participant(String token) {
        return participants.save(new ExamParticipant(session, UUID.randomUUID() + "@example.com", "응시자", InviteTokenService.hash(token), Instant.now()));
    }

    private static AttemptStateDto state(String id) {
        Instant now = Instant.now();
        return new AttemptStateDto(id, TestTasks.SELF_DEV, "openai", "test", now, now, now, null, AttemptStateDto.Status.SOLVING, List.of(), null, null);
    }

    private String login(String role, Long company) {
        AuthResponse user = AuthTestSupport.signup(auth, mail, "회원", UUID.randomUUID() + "@example.com");
        jdbc.update("update users set role = ?, company_id = ? where user_id = ?", role, company, user.user().id());
        return "Bearer " + user.token();
    }

    @SafeVarargs
    private static Map<String, Object> item(String key, int score, int max, Map<String, Object>... checks) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("name", key);
        m.put("max", max);
        m.put("score", score);
        m.put("checks", List.of(checks));
        return m;
    }

    private static Map<String, Object> check(String code, int deducted, String status, String... evidence) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("label", code + " 체크");
        m.put("deducted", deducted);
        m.put("status", status);
        m.put("evidence", List.of(evidence));
        return m;
    }

    private static Map<String, Object> report(boolean live) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("version", 2);
        r.put("total", 70);
        r.put("max", 100);
        r.put("durationSec", 600);
        r.put("timeLimitMinutes", 60);
        r.put("items", List.of(
                item("control", 10, 20, check("C1", 5, "SPLIT", "#T02")),
                item("delivery", 60, 80, check("D1", 0, "PASSED"))));
        r.put("transcript", List.of(Map.of("turn", 1, "role", "user", "text", "첫 질문"), Map.of("turn", 2, "role", "user", "text", "AI 답을 검증 없이 붙여 넣음")));
        if (live) {
            r.put("evaluationText", Map.of("strengths", List.of("결과물을 끝까지 완성했습니다."), "risks", List.of("AI 답을 검증하지 않았습니다."),
                    "byCompetency", Map.of("delivery", "끝까지 돌아가는 결과물을 만들었어요.")));
        } else {
            r.put("coachingText", Map.of("control", Map.of("did", "AI 답을 받았어요.", "why", "검증이 중요해요.", "next", "실행해 보세요.",
                    "reason", "검증 습관이 필요해요.", "practice", List.of("결과를 직접 실행해 보기", "근거를 되묻기"))));
        }
        return r;
    }

    @Test
    void 실전_리포트에는_evaluation만_있고_다른_회사는_못_본다() throws Exception {
        mvc.perform(get("/api/attempts/{id}/report", liveId).header("Authorization", login("MANAGER", COMPANY)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.coaching").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.evaluation.of").value(1))
                .andExpect(jsonPath("$.evaluation.rank").value(1))
                .andExpect(jsonPath("$.evaluation.strengths[0]").value("결과물을 끝까지 완성했습니다."))
                .andExpect(jsonPath("$.evaluation.items[0].agreement").value("SPLIT"))
                .andExpect(jsonPath("$.evaluation.items[0].evidence[0].turn").value(2))
                .andExpect(jsonPath("$.evaluation.items[1].agreement").value("AGREE"))
                .andExpect(jsonPath("$.evaluation.hiddenFlawCaught").value(true))
                .andExpect(jsonPath("$.evaluation.proctor.total").value(0))
                .andExpect(jsonPath("$.evaluation.timeLimitSec").value(3600));
        mvc.perform(get("/api/attempts/{id}/report", liveId).header("Authorization", login("MANAGER", OTHER_COMPANY))).andExpect(status().isNotFound());
    }

    @Test
    void 자가진단_리포트에는_coaching만_있다() throws Exception {
        AuthResponse user = AuthTestSupport.signup(auth, mail, "회원", UUID.randomUUID() + "@example.com");
        String id = registry.save(Attempt.self(user.user().id(), 1L, "test", Instant.now())).getId().toString();
        store.create(state(id), Map.of("src/A.java", "class A {}"));
        store.writeReport(id, report(false));
        store.save(store.load(id).withStatus(AttemptStateDto.Status.DONE));

        mvc.perform(get("/api/attempts/{id}/report", id).header("Authorization", "Bearer " + user.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.evaluation").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.coaching.grow[0].competency").value("control"))
                .andExpect(jsonPath("$.coaching.grow[0].practice[0]").value("결과를 직접 실행해 보기"))
                .andExpect(jsonPath("$.coaching.items[0].did").value("AI 답을 받았어요."))
                // 첫 응시: 지난 응시와 비교할 것이 없다(자기 자신은 비교 대상이 아니다)
                .andExpect(jsonPath("$.coaching.history").isEmpty());
    }

    @Test
    void 옛_자가진단_리포트는_문장_칸만_비고_나머지는_채운다() throws Exception {
        AuthResponse user = AuthTestSupport.signup(auth, mail, "회원", UUID.randomUUID() + "@example.com");
        String id = registry.save(Attempt.self(user.user().id(), 1L, "test", Instant.now())).getId().toString();
        store.create(state(id), Map.of("src/A.java", "class A {}"));
        Map<String, Object> old = report(false);
        old.remove("coachingText");
        store.writeReport(id, old);
        store.save(store.load(id).withStatus(AttemptStateDto.Status.DONE));

        mvc.perform(get("/api/attempts/{id}/report", id).header("Authorization", "Bearer " + user.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.coaching.items").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.coaching.grow[0].reason").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.coaching.grow[0].practice").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.coaching.history").isEmpty());
    }

    @Test
    void 회차를_만들고_고칠_때_응시자_요약_공개를_정한다() {
        Instant start = Instant.now().plusSeconds(3600);
        ExamSessionRequest base = new ExamSessionRequest(COMPANY, "공개 회차", start, start.plusSeconds(3600), false, List.of(TestTasks.LIVE_DEV));
        SessionSummaryResponse off = examSessions.create(base, 1L);
        assertThat(off.candidateSummaryVisible()).isFalse();   // 비우면 기본은 안 보임

        SessionSummaryResponse on = examSessions.create(new ExamSessionRequest(COMPANY, "공개 회차", start, start.plusSeconds(3600), false,
                List.of(TestTasks.LIVE_DEV), null, null, null, true), 1L);
        assertThat(on.candidateSummaryVisible()).isTrue();
        assertThat(examSessions.detail(on.id()).session().candidateSummaryVisible()).isTrue();

        // 고칠 때 비우면 그대로, 값을 주면 바뀐다
        assertThat(examSessions.update(on.id(), base).candidateSummaryVisible()).isTrue();
        assertThat(examSessions.update(on.id(), new ExamSessionRequest(COMPANY, "공개 회차", start, start.plusSeconds(3600), false,
                List.of(TestTasks.LIVE_DEV), null, null, null, false)).candidateSummaryVisible()).isFalse();
    }

    @Test
    void 응시자_요약은_회차에서_켰을_때만_열린다() throws Exception {
        // 꺼져 있으면(기본) 리포트도 요약도 주지 않는다
        mvc.perform(get("/api/attempts/{id}/summary", liveId).header(AttemptOwnerInterceptor.INVITE, invite)).andExpect(status().isForbidden());
        mvc.perform(get("/api/attempts/{id}/report", liveId).header(AttemptOwnerInterceptor.INVITE, invite)).andExpect(status().isUnauthorized());

        session.changeCandidateSummaryVisible(true);
        sessions.save(session);
        mvc.perform(get("/api/attempts/{id}/summary", liveId).header(AttemptOwnerInterceptor.INVITE, invite))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary[0].competency").value("delivery"))
                .andExpect(jsonPath("$.summary[0].strength").value("끝까지 돌아가는 결과물을 만들었어요."))
                .andExpect(jsonPath("$.summary[0].score").doesNotExist())
                .andExpect(jsonPath("$.rank").doesNotExist());
        // 다른 사람의 토큰, 토큰 없음은 켜 있어도 막힌다
        mvc.perform(get("/api/attempts/{id}/summary", liveId).header(AttemptOwnerInterceptor.INVITE, InviteTokenService.next())).andExpect(status().isForbidden());
        mvc.perform(get("/api/attempts/{id}/summary", liveId)).andExpect(status().isUnauthorized());
        // 리포트는 켜도 응시자에게 열리지 않는다
        mvc.perform(get("/api/attempts/{id}/report", liveId).header(AttemptOwnerInterceptor.INVITE, invite)).andExpect(status().isUnauthorized());
    }
}
