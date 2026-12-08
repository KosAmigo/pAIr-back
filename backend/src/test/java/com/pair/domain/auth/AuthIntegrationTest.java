package com.pair.domain.auth;

import com.pair.global.config.BearerIntegrationTest;

import com.pair.domain.auth.dto.EmailVerificationRequest;
import com.pair.domain.auth.dto.LoginRequest;
import com.pair.domain.auth.dto.PasswordChangeRequest;
import com.pair.domain.auth.dto.SignupRequest;
import com.pair.domain.auth.dto.WithdrawalRequest;
import com.pair.domain.auth.entity.AuthAccount;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.auth.service.AuthService;
import com.pair.domain.auth.service.RefreshCookieService;
import com.pair.domain.company.entity.Company;
import com.pair.domain.company.repository.CompanyRepository;
import com.pair.global.error.BadRequestException;
import com.pair.global.error.ConflictException;
import com.pair.global.error.UnauthorizedException;
import com.pair.global.security.HeaderCurrentUserResolver;
import com.pair.global.security.JwtTokens;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.mail.internet.MimeMessage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.infra.mail.MailLayout;

/** 가입·로그인·로그아웃과 토큰 기반 권한 확인 흐름을 H2 DB로 검증한다. */
class AuthIntegrationTest extends BearerIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired JwtTokens tokens;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthAccountRepository accounts;
    @Autowired CompanyRepository companies;
    @Autowired PlatformTransactionManager transactions;
    @Autowired DataSource dataSource;

    @Test
    void signupLoginMeAndLogout() throws Exception {
        String code = requestVerificationCode("Test@Example.com");
        MvcResult signup = mvc.perform(signup("테스트 사용자", "Test@Example.com", "secure-pass-123", code))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.email").value("test@example.com"))
                .andExpect(jsonPath("$.user.role").value("USER"))
                .andReturn();
        JsonNode signupBody = bodyAndRefresh(signup);
        assertThat(signupBody.path("user").has("companyName")).isTrue();
        assertThat(signupBody.path("user").path("companyName").isNull()).isTrue();
        String signupToken = signupBody.path("token").asText();
        String refreshToken = signupBody.path("refreshToken").asText();
        assertThat(signupBody.path("expiresIn").asLong()).isEqualTo(900);
        assertThat(signupToken.split("\\.")).hasSize(3);

        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + signupToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(signupBody.path("user").path("id").asLong()))
                .andExpect(jsonPath("$.companyName").doesNotExist());

        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"TEST@example.com","password":"secure-pass-123"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("USER"));

        MvcResult refreshed = mvc.perform(tokenRequest("/api/auth/refresh", refreshToken))
                .andExpect(status().isOk()).andReturn();
        JsonNode refreshedBody = bodyAndRefresh(refreshed);
        String newRefresh = refreshedBody.path("refreshToken").asText();
        assertThat(newRefresh).isNotEqualTo(refreshToken);
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + refreshedBody.path("token").asText()))
                .andExpect(status().isOk());
        mvc.perform(tokenRequest("/api/auth/refresh", refreshToken)).andExpect(status().isUnauthorized());
        mvc.perform(tokenRequest("/api/auth/logout", refreshToken)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + refreshToken))
                .andExpect(status().isUnauthorized());

        mvc.perform(tokenRequest("/api/auth/logout", newRefresh))
                .andExpect(status().isNoContent());
        mvc.perform(tokenRequest("/api/auth/refresh", newRefresh)).andExpect(status().isUnauthorized());
        // 로그아웃하면 그 세션의 액세스 토큰(가입 때 것, 재발급 때 것 모두)도 바로 쓸 수 없다
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + signupToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + refreshedBody.path("token").asText()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refreshTokenTravelsInHttpOnlyCookie() throws Exception {
        String email = "refresh-cookie@example.com";
        signupAccount(email);
        MvcResult loggedIn = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new LoginRequest(email, "secure-pass-123"))))
                .andExpect(status().isOk()).andReturn();
        String setCookie = loggedIn.getResponse().getHeader("Set-Cookie");
        // 스크립트가 못 읽고(HttpOnly), HTTPS 로만, 다른 사이트 요청에는 안 붙고, 인증 API 에만 붙는다
        assertThat(setCookie).startsWith(RefreshCookieService.NAME + "=").contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/api/auth", "Max-Age=604800");
        String cookie = loggedIn.getResponse().getCookie(RefreshCookieService.NAME).getValue();
        // 갱신 토큰은 본문에 없다(스크립트가 응답을 가로채도 읽을 수 없다)
        assertThat(json.readTree(loggedIn.getResponse().getContentAsString()).has("refreshToken")).isFalse();

        // 본문 없이 쿠키만으로 갱신되고, 새 쿠키로 바뀐다(옛 쿠키는 다시 못 쓴다)
        MvcResult refreshed = mvc.perform(post("/api/auth/refresh").cookie(new jakarta.servlet.http.Cookie(RefreshCookieService.NAME, cookie)))
                .andExpect(status().isOk()).andReturn();
        String next = refreshed.getResponse().getCookie(RefreshCookieService.NAME).getValue();
        assertThat(next).isNotEqualTo(cookie);
        assertThat(json.readTree(refreshed.getResponse().getContentAsString()).has("refreshToken")).isFalse();
        String access = bodyAndRefresh(refreshed).path("token").asText();
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + access)).andExpect(status().isOk());
        mvc.perform(post("/api/auth/refresh").cookie(new jakarta.servlet.http.Cookie(RefreshCookieService.NAME, cookie)))
                .andExpect(status().isUnauthorized());

        // 쿠키로 로그아웃: 세션을 지우고 쿠키도 지운다
        MvcResult out = mvc.perform(post("/api/auth/logout").cookie(new jakarta.servlet.http.Cookie(RefreshCookieService.NAME, next)))
                .andExpect(status().isNoContent()).andReturn();
        assertThat(out.getResponse().getHeader("Set-Cookie")).startsWith(RefreshCookieService.NAME + "=;").contains("Max-Age=0");
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + access)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/refresh").cookie(new jakarta.servlet.http.Cookie(RefreshCookieService.NAME, next)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refreshTokenInRequestBodyIsNoLongerAccepted() throws Exception {
        // 옛 방식(요청 본문에 갱신 토큰)으로는 갱신도 로그아웃도 안 된다. 쿠키로만 된다
        String refresh = login(signupEmail("body-only@example.com"), "secure-pass-123").path("refreshToken").asText();
        String body = "{\"refreshToken\":\"" + refresh + "\"}";
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/logout").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isNoContent());
        // 본문으로 보낸 로그아웃은 세션을 폐기하지 않았으므로 쿠키로는 그대로 갱신된다
        mvc.perform(tokenRequest("/api/auth/refresh", refresh)).andExpect(status().isOk());
    }

    @Test
    void refreshWithoutAnyTokenIsUnauthorizedAndLogoutJustClearsCookie() throws Exception {
        mvc.perform(post("/api/auth/refresh")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/logout")).andExpect(status().isNoContent())
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Max-Age=0")));
    }

    @Test
    void logoutEndsOnlyThatDevicesAccessToken() throws Exception {
        String email = "logout-device@example.com";
        JsonNode phone = signupAccount(email);
        JsonNode laptop = login(email, "secure-pass-123");

        mvc.perform(tokenRequest("/api/auth/logout", phone.path("refreshToken").asText())).andExpect(status().isNoContent());

        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + phone.path("token").asText()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + laptop.path("token").asText()))
                .andExpect(status().isOk());
        mvc.perform(tokenRequest("/api/auth/refresh", laptop.path("refreshToken").asText())).andExpect(status().isOk());
    }

    @Test
    void accessTokenStopsWorkingWhenItsSessionExpiredOrIsMissing() throws Exception {
        JsonNode session = signupAccount("session-expired@example.com");
        long userId = session.path("user").path("id").asLong();
        String token = session.path("token").asText();
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token)).andExpect(status().isOk());

        jdbc.update("update auth_refresh_sessions set expires_at = ? where user_id = ?", Instant.now().minusSeconds(1), userId);
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token)).andExpect(status().isUnauthorized());

        String unknownSession = tokens.access(userId, 0, com.pair.global.security.InviteTokenService.next(), Instant.now());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + unknownSession)).andExpect(status().isUnauthorized());
        String withoutSession = tokens.access(userId, 0, null, Instant.now());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + withoutSession)).andExpect(status().isUnauthorized());
    }

    @Test
    void companyNameIsReturnedForCompanyMembersAndReflectsChanges() throws Exception {
        Company company = companies.saveAndFlush(new Company("테스트 기업", null, null, Instant.now()));
        for (String role : new String[] { "MANAGER", "PROCTOR" }) {
            String email = role.toLowerCase() + "-profile@example.com";
            JsonNode signup = signupAccount(email);
            long userId = signup.path("user").path("id").asLong();
            jdbc.update("update users set role = ?, company_id = ? where user_id = ?", role, company.getId(), userId);

            JsonNode loggedIn = login(email, "secure-pass-123");
            assertThat(loggedIn.path("user").path("companyId").asLong()).isEqualTo(company.getId());
            assertThat(loggedIn.path("user").path("companyName").asText()).isEqualTo("테스트 기업");
            mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + loggedIn.path("token").asText()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.role").value(role))
                    .andExpect(jsonPath("$.companyName").value("테스트 기업"));
            mvc.perform(tokenRequest("/api/auth/refresh", loggedIn.path("refreshToken").asText()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.user.companyName").value("테스트 기업"));
        }

        JsonNode member = login("manager-profile@example.com", "secure-pass-123");
        jdbc.update("update companies set name = ? where company_id = ?", "변경된 기업", company.getId());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + member.path("token").asText()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.companyName").value("변경된 기업"));
        mvc.perform(tokenRequest("/api/auth/refresh", member.path("refreshToken").asText()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.companyName").value("변경된 기업"));
    }

    @Test
    @DisplayName("인증 코드 메일은 시험 초대 메일과 같은 서식(로고 머리띠·표)의 HTML 이고, 글자 본문에도 코드가 있다")
    void verificationMailUsesInviteLayout() throws Exception {
        AuthTestSupport.prepareMail(mail);
        mvc.perform(post("/api/auth/email-verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new EmailVerificationRequest("layout@example.com"))))
                .andExpect(status().isAccepted());
        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(sent.capture());
        clearInvocations(mail);

        String html = AuthTestSupport.htmlText(sent.getValue());
        String code = Pattern.compile("인증 코드: ([0-9]{6})").matcher(AuthTestSupport.plainText(sent.getValue()))
                .results().findFirst().orElseThrow().group(1);
        assertThat(html).contains("src=\"cid:" + MailLayout.LOGO_CID + "\"")
                .contains("회원가입 이메일 인증 코드").contains(code).contains("유효 시간")
                .contains("회원가입 인증을 위해 자동으로 발송");
        assertThat(sent.getValue().getSubject()).isEqualTo("[pAIr] 회원가입 이메일 인증 코드");
    }

    @Test
    void rejectsDuplicateSignupAndWrongPassword() throws Exception {
        String code = requestVerificationCode("duplicate@example.com");
        mvc.perform(signup("테스트 사용자", "duplicate@example.com", "secure-pass-123", code))
                .andExpect(status().isCreated());
        mvc.perform(signup("테스트 사용자", "duplicate@example.com", "secure-pass-123", code))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"duplicate@example.com","password":"wrong-password"}
                                """))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void consoleIdentityComesFromTokenInsteadOfCallerSuppliedHeaders() throws Exception {
        mvc.perform(get("/api/console/sessions")
                        .header(HeaderCurrentUserResolver.USER_ID, "1")
                        .header(HeaderCurrentUserResolver.ROLE, "ADMIN"))
                .andExpect(status().isUnauthorized());

        String code = requestVerificationCode("token-user@example.com");
        MvcResult signup = mvc.perform(signup("응시자", "token-user@example.com", "secure-pass-123", code))
                .andExpect(status().isCreated()).andReturn();
        String token = bodyAndRefresh(signup).path("token").asText();

        mvc.perform(get("/api/console/sessions")
                        .header("Authorization", "Bearer " + token)
                        .header(HeaderCurrentUserResolver.USER_ID, "1")
                        .header(HeaderCurrentUserResolver.ROLE, "ADMIN"))
                .andExpect(status().isForbidden());
    }

    @Test
    void signupRequiresValidEmailVerificationCode() throws Exception {
        mvc.perform(signup("미인증 사용자", "unverified@example.com", "secure-pass-123", "123456"))
                .andExpect(status().isBadRequest());

        String code = requestVerificationCode("verified@example.com");
        mvc.perform(signup("인증 사용자", "verified@example.com", "secure-pass-123", "000000".equals(code) ? "000001" : "000000"))
                .andExpect(status().isBadRequest());
        mvc.perform(signup("인증 사용자", "verified@example.com", "secure-pass-123", code))
                .andExpect(status().isCreated());
        mvc.perform(signup("인증 사용자", "verified@example.com", "secure-pass-123", code))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("가입 때 틀린 코드의 실패 횟수가 남고, 5회를 넘기면 맞는 코드도 거절한다")
    void wrongSignupCodesAreCountedAndLocked() throws Exception {
        String email = "signup-locked@example.com";
        String code = requestVerificationCode(email);
        String wrong = "000000".equals(code) ? "000001" : "000000";
        for (int i = 1; i <= 5; i++) {
            mvc.perform(signup("사용자", email, "secure-pass-123", wrong)).andExpect(status().isBadRequest());
            assertThat(jdbc.queryForObject("select failed_attempts from email_verifications where email = ?",
                    Integer.class, email)).isEqualTo(i);
        }
        mvc.perform(signup("사용자", email, "secure-pass-123", code)).andExpect(status().isBadRequest());
        assertThat(accounts.existsByEmailIgnoreCase(email)).isFalse();
    }

    @Test
    @DisplayName("남은 DB 커넥션이 1개여도 가입할 수 있다")
    void signupNeedsOnlyOneConnection() throws Exception {
        String email = "one-connection@example.com";
        String code = requestVerificationCode(email);
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        List<Connection> held = new ArrayList<>();
        try {
            for (int i = 1; i < pool.getMaximumPoolSize(); i++) held.add(pool.getConnection());
            mvc.perform(signup("사용자", email, "secure-pass-123", code)).andExpect(status().isCreated());
        } finally {
            for (Connection connection : held) connection.close();
        }
    }

    @Test
    @DisplayName("인증 메일을 보내는 동안 DB 커넥션을 쥐지 않는다")
    @SuppressWarnings("resource") // 공용 커넥션 풀이라 닫으면 다른 테스트가 깨진다
    void verificationMailIsSentWithoutHoldingConnection() throws Exception {
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        int[] activeWhileSending = { -1 };
        AuthTestSupport.prepareMail(mail);
        org.mockito.Mockito.doAnswer(inv -> {
            activeWhileSending[0] = pool.getHikariPoolMXBean().getActiveConnections();
            return null;
        }).when(mail).send(org.mockito.ArgumentMatchers.any(MimeMessage.class));
        mvc.perform(post("/api/auth/email-verifications").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new EmailVerificationRequest("no-conn@example.com"))))
                .andExpect(status().isAccepted());
        assertThat(activeWhileSending[0]).isZero();
    }

    @Test
    @DisplayName("인증 메일 발송이 실패하면 코드를 지워 바로 다시 요청할 수 있다")
    void failedVerificationMailDiscardsCodeAndAllowsImmediateRetry() throws Exception {
        String email = "mail-fail@example.com";
        AuthTestSupport.prepareMail(mail);
        org.mockito.Mockito.doThrow(new org.springframework.mail.MailSendException("smtp down"))
                .when(mail).send(org.mockito.ArgumentMatchers.any(MimeMessage.class));
        mvc.perform(post("/api/auth/email-verifications").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new EmailVerificationRequest(email))))
                .andExpect(status().is5xxServerError());
        assertThat(jdbc.queryForObject("select count(*) from email_verifications where email = ?",
                Integer.class, email)).isZero();

        org.mockito.Mockito.doNothing().when(mail).send(org.mockito.ArgumentMatchers.any(MimeMessage.class));
        mvc.perform(post("/api/auth/email-verifications").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new EmailVerificationRequest(email))))
                .andExpect(status().isAccepted());
    }

    @Test
    void rejectsExpiredTamperedWrongTypeAndLegacyTokens() throws Exception {
        String code = requestVerificationCode("jwt-check@example.com");
        MvcResult result = mvc.perform(signup("테스트 사용자", "jwt-check@example.com", "secure-pass-123", code))
                .andExpect(status().isCreated()).andReturn();
        JsonNode body = bodyAndRefresh(result);
        long userId = body.path("user").path("id").asLong();
        String access = body.path("token").asText();
        String expiredAccess = tokens.access(userId, 0, com.pair.global.security.InviteTokenService.next(),
                Instant.now().minus(JwtTokens.ACCESS_LIFETIME).minusSeconds(1));
        String expiredRefresh = tokens.refresh(userId, com.pair.global.security.InviteTokenService.next(),
                Instant.now().minus(JwtTokens.REFRESH_LIFETIME).minusSeconds(1));
        String[] parts = access.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "." + (parts[2].startsWith("A") ? "B" : "A") + parts[2].substring(1);

        for (String invalid : new String[] { expiredAccess, tampered, com.pair.global.security.InviteTokenService.next() }) {
            mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + invalid))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(tokenRequest("/api/auth/refresh", expiredRefresh)).andExpect(status().isUnauthorized());
        mvc.perform(tokenRequest("/api/auth/refresh", access)).andExpect(status().isUnauthorized());
    }

    @Test
    void inactiveAccountCannotUseOrRefreshExistingTokens() throws Exception {
        String code = requestVerificationCode("inactive-jwt@example.com");
        MvcResult result = mvc.perform(signup("테스트 사용자", "inactive-jwt@example.com", "secure-pass-123", code))
                .andExpect(status().isCreated()).andReturn();
        JsonNode body = bodyAndRefresh(result);
        jdbc.update("update users set member_status = ? where user_id = ?", "WITHDRAWN", body.path("user").path("id").asLong());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + body.path("token").asText()))
                .andExpect(status().isUnauthorized());
        mvc.perform(tokenRequest("/api/auth/refresh", body.path("refreshToken").asText()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void onlyOneConcurrentRefreshCanConsumeTheSameToken() throws Exception {
        String code = requestVerificationCode("concurrent-jwt@example.com");
        MvcResult result = mvc.perform(signup("테스트 사용자", "concurrent-jwt@example.com", "secure-pass-123", code))
                .andExpect(status().isCreated()).andReturn();
        String refresh = bodyAndRefresh(result).path("refreshToken").asText();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> tryRefresh(refresh, start));
            var second = executor.submit(() -> tryRefresh(refresh, start));
            start.countDown();
            assertThat(new boolean[] { first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS) })
                    .containsExactlyInAnyOrder(true, false);
        }
    }

    @Test
    @DisplayName("내 정보 수정: 이름만 바뀌고(앞뒤 공백 제거) 로그인은 유지된다. 빈 이름·51자·비로그인은 거부")
    void updatesOwnNameAndKeepsSession() throws Exception {
        JsonNode session = signupAccount("rename@example.com");
        String token = session.path("token").asText();

        mvc.perform(profileUpdate(token, "  새 이름  "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("새 이름"))
                .andExpect(jsonPath("$.email").value("rename@example.com"));
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("새 이름"));

        mvc.perform(profileUpdate(token, "   ")).andExpect(status().isBadRequest());
        mvc.perform(profileUpdate(token, "가".repeat(51))).andExpect(status().isBadRequest());
        mvc.perform(profileUpdate(null, "남의 이름")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.name").value("새 이름"));
    }

    @Test
    void passwordChangeRequiresCurrentPasswordAndRevokesAllDevices() throws Exception {
        String email = "password-change@example.com";
        JsonNode first = signupAccount(email);
        JsonNode second = login(email, "secure-pass-123");
        long userId = first.path("user").path("id").asLong();

        mvc.perform(passwordChange(first.path("token").asText(), "wrong-password", "new-secure-pass"))
                .andExpect(status().isUnauthorized());
        mvc.perform(passwordChange(first.path("token").asText(), "secure-pass-123", "가".repeat(25)))
                .andExpect(status().isBadRequest());
        // 현재 비밀번호와 같은 새 비밀번호는 거부한다 (실패해도 세션은 그대로)
        mvc.perform(passwordChange(first.path("token").asText(), "secure-pass-123", "secure-pass-123"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("새 비밀번호는 현재 비밀번호와 달라야 합니다."));
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + first.path("token").asText()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + second.path("token").asText()))
                .andExpect(status().isOk());

        mvc.perform(passwordChange(first.path("token").asText(), "secure-pass-123", "new-secure-pass"))
                .andExpect(status().isNoContent());
        for (JsonNode session : new JsonNode[] { first, second }) {
            mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + session.path("token").asText()))
                    .andExpect(status().isUnauthorized());
            mvc.perform(tokenRequest("/api/auth/refresh", session.path("refreshToken").asText()))
                    .andExpect(status().isUnauthorized());
        }
        assertThat(jdbc.queryForObject("select count(*) from auth_refresh_sessions where user_id = ?", Integer.class, userId))
                .isZero();
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new LoginRequest(email, "secure-pass-123"))))
                .andExpect(status().isUnauthorized());
        JsonNode renewed = login(email, "new-secure-pass");
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + renewed.path("token").asText()))
                .andExpect(status().isOk());
    }

    @Test
    void withdrawalAndRejoinRestoreAccountWithoutAnotherSignupBonus() throws Exception {
        String email = "withdraw@example.com";
        JsonNode first = signupAccount(email);
        JsonNode second = login(email, "secure-pass-123");
        long userId = first.path("user").path("id").asLong();
        String token = first.path("token").asText();
        jdbc.update("update users set role = 'PROCTOR', company_id = ? where user_id = ?", 41006L, userId);
        jdbc.update("insert into credit_ledger (user_id, amount, balance_after, reason, created_at) values (?, ?, ?, ?, ?)",
                userId, 25, 225, "REFUND", Instant.now());

        mvc.perform(withdrawal(token, "wrong-password")).andExpect(status().isUnauthorized());
        mvc.perform(withdrawal(token, "secure-pass-123")).andExpect(status().isNoContent());
        var row = jdbc.queryForMap("select email, name, password_hash, member_status, deleted_at from users where user_id = ?", userId);
        String hashedEmail = row.get("email").toString();
        assertThat(hashedEmail).matches("withdrawn:[0-9a-f]{64}").doesNotContain(email);
        assertThat(row.get("name")).isEqualTo(AuthAccount.WITHDRAWN_NAME);
        assertThat(row.get("member_status")).isEqualTo("WITHDRAWN");
        assertThat(row.get("deleted_at")).isNotNull();
        assertThat(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder()
                .matches("secure-pass-123", row.get("password_hash").toString())).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from credit_ledger where user_id = ?", Integer.class, userId))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from email_verifications where email = ?", Integer.class, email))
                .isZero();
        for (JsonNode session : new JsonNode[] { first, second }) {
            mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + session.path("token").asText()))
                    .andExpect(status().isUnauthorized());
            mvc.perform(tokenRequest("/api/auth/refresh", session.path("refreshToken").asText()))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(withdrawal(token, "secure-pass-123")).andExpect(status().isUnauthorized());
        mvc.perform(signup("새 이름", email, "new-secure-pass", "123456")).andExpect(status().isBadRequest());
        String code = requestVerificationCode("WITHDRAW@example.com");
        MvcResult result = mvc.perform(signup("새 이름", "WITHDRAW@example.com", "new-secure-pass", code))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.id").value(userId))
                .andExpect(jsonPath("$.user.email").value(email))
                .andExpect(jsonPath("$.user.name").value("새 이름"))
                .andExpect(jsonPath("$.user.role").value("USER"))
                .andExpect(jsonPath("$.user.companyId").doesNotExist())
                .andReturn();
        JsonNode rejoined = bodyAndRefresh(result);
        row = jdbc.queryForMap("select email, member_status, deleted_at, role, company_id from users where user_id = ?", userId);
        assertThat(row.get("email")).isEqualTo(email);
        assertThat(row.get("member_status")).isEqualTo("ACTIVE");
        assertThat(row.get("deleted_at")).isNull();
        assertThat(row.get("role")).isEqualTo("USER");
        assertThat(row.get("company_id")).isNull();
        assertThat(jdbc.queryForObject("select count(*) from credit_ledger where user_id = ?", Integer.class, userId))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("select balance_after from credit_ledger where user_id = ? order by ledger_id desc limit 1", Integer.class, userId))
                .isEqualTo(225);
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new LoginRequest(email, "secure-pass-123"))))
                .andExpect(status().isUnauthorized());
        login(email, "new-secure-pass");
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
        mvc.perform(tokenRequest("/api/auth/refresh", first.path("refreshToken").asText()))
                .andExpect(status().isUnauthorized());
        mvc.perform(withdrawal(rejoined.path("token").asText(), "new-secure-pass")).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("select email from users where user_id = ?", String.class, userId))
                .isEqualTo(hashedEmail);
        assertThat(signupAccount(email).path("user").path("id").asLong()).isEqualTo(userId);
        assertThat(jdbc.queryForObject("select count(*) from credit_ledger where user_id = ? and reason = 'SIGNUP'", Integer.class, userId))
                .isEqualTo(1);
    }

    @Test
    void concurrentRejoinsCannotCreateAnotherAccountOrSignupBonus() throws Exception {
        String email = "concurrent-rejoin@example.com";
        JsonNode first = signupAccount(email);
        long userId = first.path("user").path("id").asLong();
        mvc.perform(withdrawal(first.path("token").asText(), "secure-pass-123")).andExpect(status().isNoContent());
        String code = requestVerificationCode(email);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> trySignup(email, code, start));
            var two = executor.submit(() -> trySignup(email, code, start));
            start.countDown();
            assertThat(new boolean[] { one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS) })
                    .containsExactlyInAnyOrder(true, false);
        }
        assertThat(jdbc.queryForObject("select count(*) from users where email = ?", Integer.class, email)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from credit_ledger where user_id = ? and reason = 'SIGNUP'", Integer.class, userId))
                .isEqualTo(1);
    }

    @Test
    void companyRolesCannotWithdrawWhileCompanyHasUpcomingOrLiveSessions() throws Exception {
        for (String role : new String[] { "MANAGER", "PROCTOR" }) {
            JsonNode account = signupAccount(role.toLowerCase() + "-withdraw@example.com");
            long userId = account.path("user").path("id").asLong();
            long companyId = role.equals("MANAGER") ? 41001L : 41002L;
            jdbc.update("update users set role = ?, company_id = ? where user_id = ?", role, companyId, userId);
            Instant now = Instant.now();
            jdbc.update("insert into exam_sessions (company_id, title, starts_at, ends_at, proctoring, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?)",
                    companyId, "upcoming", now.plusSeconds(600), now.plusSeconds(1200), false, userId, now);
            String token = account.path("token").asText();
            mvc.perform(withdrawal(token, "secure-pass-123")).andExpect(status().isConflict());
            jdbc.update("update exam_sessions set starts_at = ?, ends_at = ? where company_id = ?",
                    now.minusSeconds(600), now.plusSeconds(600), companyId);
            mvc.perform(withdrawal(token, "secure-pass-123")).andExpect(status().isConflict());
            jdbc.update("update exam_sessions set ends_at = ? where company_id = ?", now.minusSeconds(1), companyId);
            mvc.perform(withdrawal(token, "secure-pass-123"))
                    .andExpect(status().is(role.equals("MANAGER") ? 403 : 204));
        }
    }

    @Test
    void cancelledAndOtherCompanySessionsDoNotBlockProctorWithdrawalButAdminCannotWithdraw() throws Exception {
        JsonNode account = signupAccount("cancelled-withdraw@example.com");
        long userId = account.path("user").path("id").asLong();
        long companyId = 41003L;
        jdbc.update("update users set role = 'PROCTOR', company_id = ? where user_id = ?", companyId, userId);
        Instant now = Instant.now();
        jdbc.update("insert into exam_sessions (company_id, title, starts_at, ends_at, proctoring, created_by, created_at, canceled_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                companyId, "cancelled", now.plusSeconds(600), now.plusSeconds(1200), false, userId, now, now);
        jdbc.update("insert into exam_sessions (company_id, title, starts_at, ends_at, proctoring, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?)",
                41004L, "other company", now.plusSeconds(600), now.plusSeconds(1200), false, userId, now);
        mvc.perform(withdrawal(account.path("token").asText(), "secure-pass-123")).andExpect(status().isNoContent());

        JsonNode admin = signupAccount("admin-withdraw@example.com");
        jdbc.update("update users set role = 'ADMIN' where user_id = ?", admin.path("user").path("id").asLong());
        mvc.perform(withdrawal(admin.path("token").asText(), "secure-pass-123")).andExpect(status().isForbidden());
    }

    @Test
    void withdrawalWaitsForConcurrentCompanySessionCreation() throws Exception {
        JsonNode account = signupAccount("concurrent-withdraw@example.com");
        long userId = account.path("user").path("id").asLong();
        long companyId = 41005L;
        jdbc.update("update users set role = 'PROCTOR', company_id = ? where user_id = ?", companyId, userId);
        CountDownLatch companyLocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var creation = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                accounts.lockByCompanyId(companyId);
                companyLocked.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("동시성 테스트 시간 초과");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                Instant now = Instant.now();
                jdbc.update("insert into exam_sessions (company_id, title, starts_at, ends_at, proctoring, created_by, created_at) values (?, ?, ?, ?, ?, ?, ?)",
                        companyId, "concurrent", now.plusSeconds(600), now.plusSeconds(1200), false, userId, now);
            }));
            try {
                assertThat(companyLocked.await(10, TimeUnit.SECONDS)).isTrue();
                var withdrawal = executor.submit(() -> mvc.perform(withdrawal(account.path("token").asText(), "secure-pass-123"))
                        .andReturn().getResponse().getStatus());
                release.countDown();
                creation.get(10, TimeUnit.SECONDS);
                assertThat(withdrawal.get(10, TimeUnit.SECONDS)).isEqualTo(409);
            } finally {
                release.countDown();
            }
        }
    }

    private JsonNode signupAccount(String email) throws Exception {
        String code = requestVerificationCode(email);
        MvcResult result = mvc.perform(signup("테스트 사용자", email, "secure-pass-123", code))
                .andExpect(status().isCreated()).andReturn();
        return bodyAndRefresh(result);
    }

    /** 가입만 해 두고 그 이메일을 돌려준다 */
    private String signupEmail(String email) throws Exception {
        signupAccount(email);
        return email;
    }

    private JsonNode login(String email, String password) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new LoginRequest(email, password))))
                .andExpect(status().isOk()).andReturn();
        return bodyAndRefresh(result);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder profileUpdate(String token, String name)
            throws Exception {
        var request = patch("/api/auth/me").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new com.pair.domain.auth.dto.ProfileUpdateRequest(name)));
        return token == null ? request : request.header("Authorization", "Bearer " + token);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder passwordChange(
            String token, String current, String replacement) throws Exception {
        return patch("/api/auth/password").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new PasswordChangeRequest(current, replacement, null, null)));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder withdrawal(
            String token, String current) throws Exception {
        return post("/api/auth/withdrawal").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new WithdrawalRequest(current)));
    }

    private boolean tryRefresh(String token, CountDownLatch start) throws InterruptedException {
        start.await();
        try {
            auth.refresh(token);
            return true;
        } catch (UnauthorizedException e) {
            return false;
        }
    }

    private boolean trySignup(String email, String code, CountDownLatch start) throws InterruptedException {
        start.await();
        try {
            auth.signup(new SignupRequest("재가입 사용자", email, "secure-pass-123", code, null,
                    AuthTestSupport.LEGAL_VERSION, AuthTestSupport.LEGAL_VERSION));
            return true;
        } catch (ConflictException | BadRequestException e) {
            return false;
        }
    }

    /** 갱신 토큰은 쿠키로만 받는다 */
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder tokenRequest(
            String path, String refreshToken) {
        return post(path).cookie(new jakarta.servlet.http.Cookie(RefreshCookieService.NAME, refreshToken));
    }

    /** 응답 본문(JSON)에, 쿠키로 받은 갱신 토큰을 refreshToken 으로 합쳐 돌려준다(응답 본문에는 갱신 토큰이 없다) */
    private JsonNode bodyAndRefresh(MvcResult result) throws Exception {
        JsonNode node = json.readTree(result.getResponse().getContentAsString());
        var cookie = result.getResponse().getCookie(RefreshCookieService.NAME);
        if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode object && cookie != null) object.put("refreshToken", cookie.getValue());
        return node;
    }

    private String requestVerificationCode(String email) throws Exception {
        AuthTestSupport.prepareMail(mail);
        mvc.perform(post("/api/auth/email-verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new EmailVerificationRequest(email))))
                .andExpect(status().isAccepted());
        return AuthTestSupport.sentCode(mail);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder signup(
            String name, String email, String password, String code) throws Exception {
        return post("/api/auth/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new SignupRequest(name, email, password, code, null,
                        AuthTestSupport.LEGAL_VERSION, AuthTestSupport.LEGAL_VERSION)));
    }
}
