package com.pair.global.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** 요청 ID 가 로그(MDC)와 응답 헤더에 실리고, 요청이 끝나면 지워지는지 */
class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();

    /** 요청 처리 중에 MDC 에 있던 값을 담는다 */
    private String run(MockHttpServletRequest request, MockHttpServletResponse response) throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        filter.doFilter(request, response, new MockFilterChain(new HttpServlet() {
            @Override
            protected void service(HttpServletRequest req, HttpServletResponse res) {
                seen.set(MDC.get(RequestIdFilter.MDC_KEY));
            }
        }));
        return seen.get();
    }

    @Test
    @DisplayName("nginx 가 넘긴 요청 ID 를 로그와 응답 헤더에 쓰고, 끝나면 MDC 에서 지운다")
    void usesIncomingId() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/x");
        request.addHeader(RequestIdFilter.HEADER, "0123456789abcdef0123456789abcdef");
        var response = new MockHttpServletResponse();

        assertThat(run(request, response)).isEqualTo("0123456789abcdef0123456789abcdef");
        assertThat(response.getHeader(RequestIdFilter.HEADER)).isEqualTo("0123456789abcdef0123456789abcdef");
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
    }

    @Test
    @DisplayName("헤더가 없거나 형식이 틀리면(로그 위조 방지) 새로 만든다")
    void generatesWhenMissingOrInvalid() {
        assertThat(RequestIdFilter.resolve(null)).matches("[0-9a-f]{16}");
        assertThat(RequestIdFilter.resolve("abc\n[ERROR] fake")).matches("[0-9a-f]{16}");
        assertThat(RequestIdFilter.resolve("short")).matches("[0-9a-f]{16}");
        assertThat(RequestIdFilter.resolve("x".repeat(65))).matches("[0-9a-f]{16}");
        assertThat(RequestIdFilter.resolve("abcd-1234-EFGH")).isEqualTo("abcd-1234-EFGH");
    }

    @Test
    @DisplayName("비동기 디스패치(SSE)로 다시 들어와도 처음 정한 ID 를 그대로 쓴다")
    void keepsIdAcrossAsyncDispatch() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/stream");
        String first = run(request, new MockHttpServletResponse());
        String again = run(request, new MockHttpServletResponse());
        assertThat(first).matches("[0-9a-f]{16}");
        assertThat(again).isEqualTo(first);
    }
}
