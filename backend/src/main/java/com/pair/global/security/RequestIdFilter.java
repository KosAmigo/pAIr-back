package com.pair.global.security;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 요청마다 요청 ID 를 정해 로그(MDC requestId)와 응답 헤더 X-Request-Id 에 싣는다. 한 요청의 로그를 grep 한 번으로 모을 수 있다.
 * 프런트 nginx 가 X-Request-Id($request_id)를 넘기면 그 값을 쓰고(형식이 맞을 때만, 로그 위조를 막는다), 없으면 새로 만든다.
 * 처리하지 못한 오류의 errorId 도 이 값이라, 사용자가 알려 준 오류 번호로 그 요청의 로그 전체를 찾는다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {
    public static final String HEADER = "X-Request-Id";
    public static final String MDC_KEY = "requestId";
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9-]{8,64}");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // 비동기 디스패치로 다시 들어오면 처음 정한 ID 를 그대로 쓴다
        String id = request.getAttribute(MDC_KEY) instanceof String earlier ? earlier : resolve(request.getHeader(HEADER));
        request.setAttribute(MDC_KEY, id);
        MDC.put(MDC_KEY, id);
        if (!response.containsHeader(HEADER)) response.setHeader(HEADER, id);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }

    /** 들어온 값이 형식에 맞으면 그대로, 아니면 새 ID(16자리 16진수) */
    static String resolve(String incoming) {
        if (incoming != null && VALID.matcher(incoming).matches()) return incoming;
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    /** 비동기 디스패치(SSE 등)에도 같은 ID 를 싣는다 */
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }
}
