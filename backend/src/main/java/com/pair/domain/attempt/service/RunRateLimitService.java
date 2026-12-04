package com.pair.domain.attempt.service;

import java.util.Map;

import org.springframework.stereotype.Service;

import com.pair.domain.attempt.exception.TooManyRunsException;
import com.pair.global.config.PairProperties;
import com.pair.global.security.RateCounter;

/**
 * 빌드·실행(컨테이너를 만드는 요청)을 한 사람이 너무 자주 누르지 못하게 한다. 한 사람이 동시 실행 자리를 계속 차지하면
 * 다른 응시자가 줄을 서다 503 을 받기 때문이다. 키 하나당 최근 1분 안의 횟수를 세고, 넘으면 TooManyRunsException(429).
 * 세는 곳은 RateCounter(운영은 Redis 라 배포해도 이어지고 블루그린 두 서버가 같이 센다).
 */
@Service
public class RunRateLimitService {

    /** 입력 중 컴파일 검사(C++)는 빌드·실행 횟수와 따로 센다. 입력이 멈출 때마다 부르므로 빌드·실행보다 넉넉하다 */
    private static final int LIVE_CHECK_PER_MINUTE = 20;

    private final RateCounter counter;
    private final int perMinute;

    public RunRateLimitService(PairProperties props, RateCounter counter) {
        this.counter = counter;
        this.perMinute = props.run().rateLimitPerMinute();
    }

    /** 입력 중 컴파일 검사 한 번을 센다. 한도를 넘으면 던진다(화면은 이전 밑줄을 그대로 둔다) */
    public void checkLive(String key) {
        RateCounter.Result r = counter.tryAcquire(Map.of("live:" + key, LIVE_CHECK_PER_MINUTE), RateCounter.ONE_MINUTE);
        if (!r.allowed()) {
            throw new TooManyRunsException("입력 중 검사를 너무 자주 요청했습니다. " + r.maxWait() + "초 뒤에 다시 시도해 주세요.");
        }
    }

    /** 이번 요청을 센다. 1분에 허용한 횟수를 넘었으면 던진다(넘은 요청은 세지 않는다) */
    public void check(String key) {
        RateCounter.Result r = counter.tryAcquire(Map.of("run:" + key, perMinute), RateCounter.ONE_MINUTE);
        if (!r.allowed()) {
            throw new TooManyRunsException("빌드·실행을 너무 자주 눌렀습니다. 1분에 " + perMinute + "번까지 할 수 있습니다. "
                    + r.maxWait() + "초 뒤에 다시 시도해 주세요.");
        }
    }
}
