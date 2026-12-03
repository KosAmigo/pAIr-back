package com.pair.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.auth.repository.AuthAccountRepository;
import com.pair.domain.auth.repository.UserConsentRepository;
import com.pair.domain.auth.service.AuthService;
import com.pair.global.config.BearerIntegrationTest;

/** 가입할 때 동의한 이용약관·개인정보 처리방침 버전과 시각을 남기고, 동의 없이는 가입하지 않는다 */
class SignupConsentIntegrationTest extends BearerIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired AuthAccountRepository accounts;
    @Autowired UserConsentRepository consents;

    @Test
    void signupStoresAgreedVersions() throws Exception {
        String email = UUID.randomUUID() + "@example.com";
        String code = verificationCode(email);

        String body = mvc.perform(signup(email, code, Map.of("termsVersion", "2026-12-03", "privacyVersion", "2026-12-04")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();

        long userId = json.readTree(body).path("user").path("id").asLong();
        assertThat(consents.findByUserIdOrderByAgreedAtDesc(userId)).singleElement().satisfies(c -> {
            assertThat(c.getTermsVersion()).isEqualTo("2026-12-03");
            assertThat(c.getPrivacyVersion()).isEqualTo("2026-12-04");
            assertThat(c.getAgreedAt()).isNotNull();
        });
    }

    @Test
    void signupWithoutConsentIsRejected() throws Exception {
        String email = UUID.randomUUID() + "@example.com";
        String code = verificationCode(email);

        mvc.perform(signup(email, code, Map.of("termsVersion", "2026-12-03"))).andExpect(status().isBadRequest());

        assertThat(accounts.existsByEmailIgnoreCase(email)).isFalse();
    }

    private String verificationCode(String email) {
        AuthTestSupport.prepareMail(mail);
        clearInvocations(mail);
        auth.requestEmailVerification(email);
        return AuthTestSupport.sentCode(mail);
    }

    private MockHttpServletRequestBuilder signup(
            String email, String code, Map<String, String> agreed) throws Exception {
        var body = new HashMap<>(Map.of("name", "동의 확인", "email", email, "password", "password123", "code", code));
        body.putAll(agreed);
        return post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
    }
}
