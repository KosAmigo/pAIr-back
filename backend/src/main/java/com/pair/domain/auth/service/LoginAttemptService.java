package com.pair.domain.auth.service;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import org.springframework.stereotype.Service;

import com.pair.domain.auth.exception.TooManyLoginAttemptsException;
import com.pair.global.config.LoginLimitProperties;
import com.pair.global.error.UnauthorizedException;
import com.pair.global.security.RateCounter;

/**
 * 로그인 실패 횟수 제한. 비밀번호 무차별 대입(봇)을 막는다. 넘으면 비밀번호가 맞아도 TooManyLoginAttemptsException(429).
 * 가입 여부가 드러나지 않게 없는 계정도 똑같이 센다.
 * 동시에 여러 번 보내 제한을 앞지르지 못하도록 확인하기 전에 먼저 세고, 실패가 아니면 되돌린다.
 * 세는 곳은 RateCounter(운영은 Redis 라 배포해도 실패 횟수가 남고, 블루그린 두 서버가 같이 센다).
 */
@Service
public class LoginAttemptService {

    private final LoginLimitProperties limits;
    private final RateCounter counter;

    public LoginAttemptService(LoginLimitProperties limits, RateCounter counter) {
        this.limits = limits;
        this.counter = counter;
    }

    /** login 을 실행하고 실패(UnauthorizedException)를 센다. 성공하면 이 사람(이메일+IP)의 실패 기록을 지운다 */
    public <T> T guard(String email, String ip, Supplier<T> login) {
        String normalized = email.strip().toLowerCase(Locale.ROOT);
        String both = "login:both:" + normalized + "|" + ip;
        Map<String, Integer> keys = new LinkedHashMap<>();
        keys.put(both, limits.perEmailAndIp());
        keys.put("login:email:" + normalized, limits.perEmail());
        keys.put("login:ip:" + ip, limits.perIp());
        // 막힌 요청은 세지 않는다. 계속 눌러도 대기 시간이 늘어나지 않는다
        RateCounter.Result reserved = counter.tryAcquire(keys, limits.window());
        if (!reserved.allowed()) throw new TooManyLoginAttemptsException(reserved.maxWait());
        T result;
        try {
            result = login.get();
        } catch (UnauthorizedException e) {
            throw e;
        } catch (RuntimeException | Error e) {
            // DB 오류처럼 비밀번호와 상관없는 실패는 세지 않는다
            counter.release(keys.keySet(), reserved.id());
            throw e;
        }
        counter.release(keys.keySet(), reserved.id());
        counter.clear(both);
        return result;
    }
}
