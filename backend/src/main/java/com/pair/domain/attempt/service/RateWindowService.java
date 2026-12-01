package com.pair.domain.attempt.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Deque;

/** 호출 횟수 제한(채팅·실행)이 같이 쓰는 1분 창 계산: 오래된 기록 버리기, 다시 시도까지 남은 초 */
final class RateWindowService {

    static final Duration WINDOW = Duration.ofMinutes(1);

    private RateWindowService() {}

    /** 창(1분)보다 오래된 기록을 앞에서부터 버린다 */
    static void prune(Deque<Instant> q, Instant now) {
        while (!q.isEmpty() && Duration.between(q.peekFirst(), now).compareTo(WINDOW) >= 0) q.pollFirst();
    }

    /** 가장 오래된 기록이 창 밖으로 나갈 때까지 남은 초(올림, 최소 1). q 는 비어 있으면 안 된다 */
    static long waitSeconds(Deque<Instant> q, Instant now) {
        return Math.max(1, Duration.between(now, q.getFirst().plus(WINDOW)).toSeconds() + 1);
    }
}
