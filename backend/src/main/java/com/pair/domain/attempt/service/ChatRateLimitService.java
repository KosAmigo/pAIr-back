package com.pair.domain.attempt.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.pair.domain.attempt.exception.TooManyChatsException;

/**
 * AI 채팅 분당 호출 제한(FR-010·NFR-009). 한 사람(자가진단은 회원 1명, 실전은 응시 1건)은 1분에 perUser 번,
 * 서비스 전체는 1분에 total 번까지. 스트림을 열기 전에 확인해 넘으면 TooManyChatsException(429)을 던진다.
 * 두 한도를 함께 보고 둘 다 통과한 요청만 센다(막힌 요청은 세지 않는다).
 * 서버 메모리에서 세므로 서버 1대 기준이다(빌드·실행 제한 RunRateLimitService 와 같다).
 */
@Service
public class ChatRateLimitService {

    /** 키가 이만큼 쌓이면 1분이 지나 비어 있는 키를 한 번 쓸어 낸다 */
    private static final int SWEEP_AT = 1000;

    private final Clock clock;
    private final int perUser;
    private final int total;
    private final Map<String, Deque<Instant>> calls = new HashMap<>();
    private final Deque<Instant> all = new ArrayDeque<>();

    public ChatRateLimitService(Clock clock,
            @Value("${pair.assistant.rate-limit-per-minute:10}") int perUser,
            @Value("${pair.assistant.total-rate-limit-per-minute:300}") int total) {
        if (perUser <= 0 || total <= 0) throw new IllegalArgumentException("AI 채팅 분당 제한은 양수여야 합니다.");
        this.clock = clock;
        this.perUser = perUser;
        this.total = total;
    }

    /** 이번 질문을 센다. 1분 한도를 넘었으면 던진다. 센 시각을 돌려주며, 답을 못 받았을 때 {@link #refund} 에 넘긴다 */
    public Instant check(String key) {
        Instant now = clock.instant();
        synchronized (calls) {
            if (calls.size() >= SWEEP_AT) sweep(now);
            Deque<Instant> mine = calls.computeIfAbsent(key, k -> new ArrayDeque<>());
            RateWindowService.prune(mine, now);
            RateWindowService.prune(all, now);
            if (!mine.isEmpty() && mine.size() >= perUser) {
                long wait = RateWindowService.waitSeconds(mine, now);
                throw new TooManyChatsException("AI 질문을 너무 자주 보냈습니다. 1분에 " + perUser + "번까지 보낼 수 있습니다. "
                        + wait + "초 뒤에 다시 보내 주세요.", wait);
            }
            if (!all.isEmpty() && all.size() >= total) {
                long wait = RateWindowService.waitSeconds(all, now);
                throw new TooManyChatsException("지금 AI 질문이 몰려 잠시 받을 수 없습니다. " + wait + "초 뒤에 다시 보내 주세요.", wait);
            }
            mine.addLast(now);
            all.addLast(now);
            return now;
        }
    }

    /** 답을 못 받고 끝난 질문은 횟수에서 뺀다(AI 오류·멈춤·앞 질문 처리 중 거절). 이미 창 밖으로 나간 기록이면 아무 일도 없다 */
    public void refund(String key, Instant at) {
        synchronized (calls) {
            Deque<Instant> mine = calls.get(key);
            if (mine != null) mine.removeFirstOccurrence(at);
            all.removeFirstOccurrence(at);
        }
    }

    private void sweep(Instant now) {
        calls.values().forEach(q -> RateWindowService.prune(q, now));
        calls.values().removeIf(Deque::isEmpty);
    }
}
