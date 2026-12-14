package com.pair.domain.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.auth.AuthTestSupport;
import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.credit.entity.CreditLedger;
import com.pair.domain.credit.exception.InsufficientCreditException;
import com.pair.domain.credit.repository.CreditLedgerRepository;
import com.pair.domain.credit.service.CreditService;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ExamSessionRepository;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.global.security.AttemptOwnerInterceptor;
import com.pair.global.security.InviteTokenService;

/** 리포트 근거 질문의 경로 권한(스위치 꺼짐, 실전 응시자 403, 남의 회사 403)과 크레딧 장부(차감, 환불, 관리자 면제, 부족) */
class ReportAskIntegrationTest extends BearerIntegrationTest {

    private static final long COMPANY = 41208L;
    private static final String BODY = "{\"question\":\"왜 이 점수야?\"}";

    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired AttemptRegistryService registry;
    @Autowired AttemptStateRepository store;
    @Autowired ExamSessionRepository sessions;
    @Autowired ExamParticipantRepository participants;
    @Autowired TaskRepository tasks;
    @Autowired JdbcTemplate jdbc;
    @Autowired CreditService credits;
    @Autowired CreditLedgerRepository ledger;
    @Autowired TransactionTemplate transactions;

    String invite;
    String liveId;

    @BeforeEach
    void setUp() {
        TestTasks.seed(tasks);
        Instant now = Instant.now();
        ExamSession session = sessions.save(new ExamSession(COMPANY, "회차", now.minusSeconds(60), now.plusSeconds(3600), true, List.of(3L), 1L, now));
        invite = InviteTokenService.next();
        ExamParticipant p = participants.save(new ExamParticipant(session, UUID.randomUUID() + "@example.com", "응시자", InviteTokenService.hash(invite), now));
        liveId = registry.save(Attempt.live(p.getId(), 3L, "test", now)).getId().toString();
        store.create(state(liveId), Map.of("src/A.java", "class A {}"));
        store.writeReport(liveId, Map.of("version", 2, "total", 70, "max", 100, "items", List.of()));
        store.save(store.load(liveId).withStatus(AttemptStateDto.Status.DONE));
    }

    private static AttemptStateDto state(String id) {
        Instant now = Instant.now();
        return new AttemptStateDto(id, TestTasks.SELF_DEV, "openai", "test", now, now, now, null, AttemptStateDto.Status.SOLVING, List.of(), null, null);
    }

    private AuthResponse signup(String role, Long company) {
        AuthResponse user = AuthTestSupport.signup(auth, mail, "회원", UUID.randomUUID() + "@example.com");
        if (!"USER".equals(role)) jdbc.update("update users set role = ?, company_id = ? where user_id = ?", role, company, user.user().id());
        return user;
    }

    private String selfAttempt(AuthResponse user) {
        String id = registry.save(Attempt.self(user.user().id(), 1L, "test", Instant.now())).getId().toString();
        store.create(state(id), Map.of("src/A.java", "class A {}"));
        store.writeReport(id, Map.of("version", 2, "total", 70, "max", 100, "items", List.of()));
        store.save(store.load(id).withStatus(AttemptStateDto.Status.DONE));
        return id;
    }

    @Test
    void 스위치_기본값은_켜짐이라_자가진단_리포트의_reportAsk가_켜짐() throws Exception {
        AuthResponse user = signup("USER", null);
        String id = selfAttempt(user);

        mvc.perform(get("/api/attempts/{id}/report", id).header("Authorization", "Bearer " + user.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reportAsk.enabled").value(true));
    }

    @Test
    void 실전_응시자_본인은_초대_링크로도_403() throws Exception {
        mvc.perform(post("/api/attempts/{id}/report/ask", liveId).header(AttemptOwnerInterceptor.INVITE, invite)
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isForbidden());
        mvc.perform(post("/api/attempts/{id}/report/ask", liveId).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 다른_회사_담당자와_일반_회원은_실전_응시에_질문할_수_없다() throws Exception {
        AuthResponse other = signup("MANAGER", COMPANY + 1);
        AuthResponse user = signup("USER", null);
        mvc.perform(post("/api/attempts/{id}/report/ask", liveId).header("Authorization", "Bearer " + other.token())
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isNotFound());   // 다른 회사 회차는 존재를 숨긴다(리포트 조회와 같은 규칙)
        mvc.perform(post("/api/attempts/{id}/report/ask", liveId).header("Authorization", "Bearer " + user.token())
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isForbidden());
    }

    @Test
    void 남의_자가진단_응시에는_질문할_수_없다() throws Exception {
        AuthResponse owner = signup("USER", null);
        AuthResponse other = signup("USER", null);
        String id = selfAttempt(owner);
        mvc.perform(post("/api/attempts/{id}/report/ask", id).header("Authorization", "Bearer " + other.token())
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isForbidden());
    }

    @Test
    void 관리자도_남의_자가진단_리포트는_응시자_경로로_못_보고_질문도_못_한다_관리자_경로로만_된다() throws Exception {
        AuthResponse owner = signup("USER", null);
        AuthResponse admin = signup("ADMIN", null);
        String id = selfAttempt(owner);
        String bearer = "Bearer " + admin.token();

        // 리포트 조회와 질문이 같은 규칙: 응시자 경로(/api/attempts/{id}/**)는 응시 본인만
        mvc.perform(get("/api/attempts/{id}/report", id).header("Authorization", bearer)).andExpect(status().isForbidden());
        mvc.perform(post("/api/attempts/{id}/report/ask", id).header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isForbidden());
        // 관리자는 전용 경로로 본다(권한 통과 뒤 없는 응시면 404, AI 는 부르지 않는다). 응시자는 이 경로를 못 쓴다
        mvc.perform(post("/api/admin/attempts/{id}/report/ask", 99999999L).header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isNotFound());
        mvc.perform(post("/api/admin/attempts/{id}/report/ask", id).header("Authorization", "Bearer " + owner.token())
                .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isForbidden());
    }

    @Test
    void 질문은_1에서_500자() throws Exception {
        AuthResponse user = signup("USER", null);
        String id = selfAttempt(user);
        mvc.perform(post("/api/attempts/{id}/report/ask", id).header("Authorization", "Bearer " + user.token())
                .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void 질문_크레딧은_차감하고_환불하며_관리자는_면제() {
        long userId = signup("USER", null).user().id();
        assertThat(credits.balance(userId)).isEqualTo(300);

        Long chargeId = transactions.execute(s -> credits.chargeReportAsk(userId));
        assertThat(chargeId).isNotNull();
        assertThat(credits.balance(userId)).isEqualTo(280);
        CreditLedger charge = ledger.findFirstByUserIdOrderByIdDesc(userId).orElseThrow();
        assertThat(charge.getId()).isEqualTo(chargeId);
        assertThat(charge.getReason()).isEqualTo("REPORT_ASK");
        assertThat(charge.getAmount()).isEqualTo(-20);

        Integer after = transactions.execute(s -> credits.refundReportAsk(userId, chargeId));
        assertThat(after).isEqualTo(300);
        Integer again = transactions.execute(s -> credits.refundReportAsk(userId, chargeId));
        assertThat(again).isEqualTo(300); // 같은 차감은 한 번만 돌려준다
        CreditLedger refund = ledger.findFirstByUserIdOrderByIdDesc(userId).orElseThrow();
        assertThat(refund.getReason()).isEqualTo("REPORT_ASK_REFUND");
        assertThat(refund.getAmount()).isEqualTo(20);

        long adminId = signup("ADMIN", null).user().id();
        Long adminCharged = transactions.execute(s -> credits.chargeReportAsk(adminId));
        assertThat(adminCharged).isNull();
        assertThat(ledger.findFirstByUserIdOrderByIdDesc(adminId).map(CreditLedger::getReason)).hasValue("SIGNUP");
    }

    @Test
    void 잔액이_모자라면_차감하지_않고_예외() {
        long userId = signup("USER", null).user().id();
        for (int i = 0; i < 15; i++) transactions.executeWithoutResult(s -> credits.chargeReportAsk(userId));
        assertThat(credits.balance(userId)).isZero();

        assertThatThrownBy(() -> transactions.executeWithoutResult(s -> credits.chargeReportAsk(userId))).isInstanceOf(InsufficientCreditException.class);
        assertThat(credits.balance(userId)).isZero();
    }
}
