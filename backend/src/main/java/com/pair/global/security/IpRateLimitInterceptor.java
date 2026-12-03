package com.pair.global.security;

import java.time.Duration;
import java.util.Map;

import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import com.pair.global.config.IpLimitProperties;
import com.pair.global.error.TooManyRequestsException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 로그인하지 않고 부를 수 있는 API(인증 메일, 가입, 기업 문의)를 한 IP 에서 너무 많이 부르지 못하게 한다(429).
 * 이메일을 바꿔 가며 메일을 보내거나 계정·문의를 대량으로 만드는 봇을 막는다. 내용이 틀린 요청도 센다.
 * 세는 곳은 RateCounter(운영은 Redis 라 배포해도 이어지고 블루그린 두 서버가 같이 센다).
 */
@Component
public class IpRateLimitInterceptor implements HandlerInterceptor {

    private record Rule(String name, int limit) {}

    private final ClientIpResolver clientIp;
    private final RateCounter counter;
    private final Duration window;
    /** 컨트롤러 경로 → 제한. 같은 이름은 횟수를 합쳐서 센다 */
    private final Map<String, Rule> rules;

    public IpRateLimitInterceptor(IpLimitProperties limits, ClientIpResolver clientIp, RateCounter counter) {
        this.clientIp = clientIp;
        this.counter = counter;
        this.window = limits.window();
        Rule mail = new Rule("mail", limits.mail());
        Rule signup = new Rule("signup", limits.signup());
        this.rules = Map.of(
                "/api/auth/email-verifications", mail,
                "/api/company-invites/{token}/email-verifications", mail,
                "/api/auth/signup", signup,
                "/api/company-invites/accept", signup,
                "/api/company-inquiries", new Rule("inquiry", limits.inquiry()));
    }

    /** 이 검사를 걸 경로 (AuthWebConfig) */
    public String[] paths() {
        return rules.keySet().toArray(String[]::new);
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull Object handler) {
        if (!"POST".equals(request.getMethod())) return true;
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        Rule rule = pattern == null ? null : rules.get(pattern.toString());
        if (rule == null) return true;
        // 막힌 요청은 세지 않는다. 계속 보내도 대기 시간이 늘어나지 않는다
        RateCounter.Result r = counter.tryAcquire(Map.of("ip:" + rule.name() + "|" + clientIp.resolve(request), rule.limit()), window);
        if (!r.allowed()) throw new TooManyRequestsException(r.maxWait());
        return true;
    }
}
