package com.pair.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pair.domain.auth.dto.AuthResponse;
import com.pair.domain.auth.dto.SignupRequest;
import com.pair.domain.auth.dto.WithdrawalRequest;
import com.pair.domain.auth.service.AuthService;
import com.pair.global.config.BearerIntegrationTest;
import com.pair.global.error.ConflictException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** 닉네임(가입·변경·중복·탈퇴 시 비움)과 랭킹 공개 동의 */
class NicknameIntegrationTest extends BearerIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired AuthService auth;

    @Test
    void availabilityChecksFormatReservedAndDuplicatesIgnoringCase() throws Exception {
        String nick = uniqueNick();
        mvc.perform(get("/api/auth/nicknames/availability").param("nickname", " " + nick + " "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true));
        mvc.perform(get("/api/auth/nicknames/availability").param("nickname", "a"))
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.message").value("닉네임은 2~12자의 한글, 영문, 숫자, 밑줄(_)만 쓸 수 있습니다."));
        mvc.perform(get("/api/auth/nicknames/availability").param("nickname", "공백 있음"))
                .andExpect(jsonPath("$.available").value(false));
        mvc.perform(get("/api/auth/nicknames/availability").param("nickname", "Admin"))
                .andExpect(jsonPath("$.available").value(false));

        signupWith(nick);
        mvc.perform(get("/api/auth/nicknames/availability").param("nickname", nick.toUpperCase()))
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.message").value("이미 사용 중인 닉네임입니다."));
        // 대소문자만 다른 닉네임으로는 가입할 수 없다
        assertThatThrownBy(() -> signupWith(nick.toUpperCase())).isInstanceOf(ConflictException.class);
    }

    @Test
    void signupStoresNicknameAndLoginUserSeesIt() {
        String nick = uniqueNick();
        AuthResponse signed = signupWith(nick);
        assertThat(signed.user().nickname()).isEqualTo(nick);
        assertThat(signed.user().rankingPublic()).isFalse();
    }

    @Test
    void rankingNeedsNicknameAndNicknameCanChange() throws Exception {
        AuthResponse signed = AuthTestSupport.signup(auth, mail, "닉네임없음", email());
        String bearer = "Bearer " + signed.token();
        mvc.perform(patch("/api/auth/me/ranking").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"rankingPublic\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("랭킹을 공개하려면 먼저 닉네임을 정해 주세요."));

        String nick = uniqueNick();
        mvc.perform(patch("/api/auth/me/nickname").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"" + nick + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value(nick));
        // 본인의 지금 닉네임은 쓸 수 있다고 본다
        mvc.perform(get("/api/auth/nicknames/availability").param("nickname", nick).header("Authorization", bearer))
                .andExpect(jsonPath("$.available").value(true));
        mvc.perform(patch("/api/auth/me/nickname").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"x\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/auth/me/ranking").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"rankingPublic\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rankingPublic").value(true));
        mvc.perform(get("/api/auth/me").header("Authorization", bearer))
                .andExpect(jsonPath("$.nickname").value(nick))
                .andExpect(jsonPath("$.rankingPublic").value(true));
    }

    @Test
    void withdrawalFreesTheNickname() throws Exception {
        String nick = uniqueNick();
        AuthResponse signed = signupWith(nick);
        auth.withdraw(signed.token(), new WithdrawalRequest("password123"));
        mvc.perform(get("/api/auth/nicknames/availability").param("nickname", nick))
                .andExpect(jsonPath("$.available").value(true));
    }

    private AuthResponse signupWith(String nickname) {
        String email = email();
        AuthTestSupport.prepareMail(mail);
        auth.requestEmailVerification(email);
        return auth.signup(new SignupRequest("닉네임", email, "password123", AuthTestSupport.sentCode(mail), nickname,
                AuthTestSupport.LEGAL_VERSION, AuthTestSupport.LEGAL_VERSION));
    }

    private static String email() {
        return "nick-" + UUID.randomUUID() + "@example.com";
    }

    /** 다른 테스트와 겹치지 않는 12자 이하 닉네임 */
    private static String uniqueNick() {
        return "n" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }
}
