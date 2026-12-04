package com.pair.domain.attempt.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.pair.domain.attempt.exception.TooManyChatsException;
import com.pair.global.security.RateCounter;

/**
 * AI 채팅 분당 호출 제한(FR-010·NFR-009). 한 사람(자가진단은 회원 1명, 실전은 응시 1건)은 1분에 perUser 번,
 * 서비스 전체는 1분에 total 번까지. 스트림을 열기 전에 확인해 넘으면 TooManyChatsException(429)을 던진다.
 * 두 한도를 함께 보고 둘 다 통과한 요청만 센다(막힌 요청은 세지 않는다). 세는 곳은 RateCounter(운영은 Redis).
 */
@Service
public class ChatRateLimitService {

    private static final String TOTAL = "chat:all";

    private final RateCounter counter;
    private final int perUser;
    private final int total;

    public ChatRateLimitService(RateCounter counter,
            @Value("${pair.assistant.rate-limit-per-minute:10}") int perUser,
            @Value("${pair.assistant.total-rate-limit-per-minute:300}") int total) {
        if (perUser <= 0 || total <= 0) throw new IllegalArgumentException("AI 채팅 분당 제한은 양수여야 합니다.");
        this.counter = counter;
        this.perUser = perUser;
        this.total = total;
    }

    /** 이번 질문을 센다. 1분 한도를 넘었으면 던진다. 센 기록 id 를 돌려주며, 답을 못 받았을 때 {@link #refund} 에 넘긴다 */
    public String check(String key) {
        Map<String, Integer> limits = new LinkedHashMap<>();
        limits.put(userKey(key), perUser);
        limits.put(TOTAL, total);
        RateCounter.Result r = counter.tryAcquire(limits, RateCounter.ONE_MINUTE);
        Long mine = r.blocked().get(userKey(key));
        if (mine != null) {
            throw new TooManyChatsException("AI 질문을 너무 자주 보냈습니다. 1분에 " + perUser + "번까지 보낼 수 있습니다. "
                    + mine + "초 뒤에 다시 보내 주세요.", mine);
        }
        Long all = r.blocked().get(TOTAL);
        if (all != null) throw new TooManyChatsException("지금 AI 질문이 몰려 잠시 받을 수 없습니다. " + all + "초 뒤에 다시 보내 주세요.", all);
        return r.id();
    }

    /** 답을 못 받고 끝난 질문은 횟수에서 뺀다(AI 오류·멈춤·앞 질문 처리 중 거절). 이미 창 밖으로 나간 기록이면 아무 일도 없다 */
    public void refund(String key, String id) {
        counter.release(List.of(userKey(key), TOTAL), id);
    }

    private static String userKey(String key) {
        return "chat:" + key;
    }
}
