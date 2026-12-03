package com.pair.global.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

/** 개발용 헤더 인증은 운영(prod)에서 켜지지 않는다: 켜면 헤더만으로 누구나 관리자가 된다 */
class HeaderCurrentUserResolverTest {

    @ParameterizedTest
    @ValueSource(strings = { "prod", "PROD", " prod " })
    void refusesToStartInProduction(String env) {
        assertThatThrownBy(() -> new HeaderCurrentUserResolver(env))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("pair.auth.mode=header");
    }

    @Test
    void localServerTrustsHeaders() {
        var request = new MockHttpServletRequest();
        request.addHeader(HeaderCurrentUserResolver.USER_ID, "7");
        request.addHeader(HeaderCurrentUserResolver.ROLE, "admin");

        assertThat(new HeaderCurrentUserResolver("local-pc").resolve(request))
                .hasValueSatisfying(user -> assertThat(user.isAdmin()).isTrue());
    }
}
