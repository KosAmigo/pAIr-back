package com.pair.domain.exam.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.attempt.repository.ChatTurnRepository;
import com.pair.domain.exam.dto.SessionAiCostResponse;
import com.pair.domain.exam.dto.SessionAiCostResponse.ModelLine;
import com.pair.domain.exam.dto.SessionAiCostResponse.Part;
import com.pair.domain.scoring.repository.JudgeCallRepository;
import com.pair.global.config.PairProperties;

/**
 * 회차 AI 비용: 회차 응시자들의 AI 채팅(chat_turns)과 채점 모델 호출(judge_calls) 토큰을 모델별로 더하고 설정 단가를 곱한다.
 * 회사·회차별 값은 Prometheus 라벨로 내면 종류가 끝없이 늘어나므로(AiMetrics 참고) 지표가 아니라 DB 에서 계산한다.
 */
@Service
public class SessionAiCostService {

    /** 배치 API 가격 배율 (GraderService.BATCH_DISCOUNT 와 같음) */
    static final double BATCH_DISCOUNT = 0.5;

    private static final double PER_TOKEN = 1_000_000.0;

    private final ChatTurnRepository chatTurns;
    private final JudgeCallRepository judgeCalls;
    private final AttemptRepository attempts;
    private final Map<String, PairProperties.Price> pricing;

    public SessionAiCostService(ChatTurnRepository chatTurns, JudgeCallRepository judgeCalls, AttemptRepository attempts,
            PairProperties props) {
        this.chatTurns = chatTurns;
        this.judgeCalls = judgeCalls;
        this.attempts = attempts;
        this.pricing = props.pricing() == null ? Map.of() : props.pricing();
    }

    @Transactional(readOnly = true)
    public SessionAiCostResponse cost(long sessionId) {
        TreeSet<String> unpriced = new TreeSet<>();
        List<ModelLine> chatLines = new ArrayList<>();
        for (ChatTurnRepository.ModelUsage u : chatTurns.sumBySession(sessionId)) {
            chatLines.add(priced(u.getModel(), u.getCalls(), u.getInputTokens(), u.getOutputTokens(), 0, unpriced));
        }
        List<ModelLine> scoringLines = new ArrayList<>();
        for (JudgeCallRepository.ModelUsage u : judgeCalls.sumBySession(sessionId)) {
            scoringLines.add(priced(u.getModel(), u.getCalls(), u.getInputTokens(), u.getOutputTokens(), u.getCachedTokens(),
                    u.getBatchInputTokens(), u.getBatchOutputTokens(), unpriced));
        }
        // 제출 직후 후속 질문을 뽑는 호출도 채점 쪽 비용으로 센다
        for (AttemptRepository.FollowUpUsage u : attempts.followUpUsageBySession(sessionId)) {
            scoringLines.add(priced(u.getModel(), u.getCalls(), u.getInputTokens(), u.getOutputTokens(), 0, unpriced));
        }
        Part chat = sum(chatLines);
        Part scoring = sum(scoringLines);
        long n = attempts.countBySession(sessionId);
        double total = round(chat.usd() + scoring.usd());
        return new SessionAiCostResponse(sessionId, n, total, n == 0 ? null : round(total / n), chat, scoring, List.copyOf(unpriced));
    }

    /** 모델 한 줄의 예상 비용. 단가가 없으면 usd 는 null 이고 unpriced 에 이름을 더한다 (관리자 통계도 같은 계산을 쓴다) */
    public ModelLine priced(String model, long calls, long in, long out, long cached, java.util.Set<String> unpriced) {
        return priced(model, calls, in, out, cached, 0, 0, unpriced);
    }

    /** 배치 API(절반 가격)로 받은 토큰(batchIn, batchOut)은 in, out 에 들어 있고, 그만큼은 단가의 BATCH_DISCOUNT 배로 센다 */
    public ModelLine priced(String model, long calls, long in, long out, long cached, long batchIn, long batchOut,
            java.util.Set<String> unpriced) {
        String name = model == null || model.isBlank() ? "(모름)" : model;
        PairProperties.Price p = pricing.get(name);
        if (p == null) unpriced.add(name);
        Double usd = p == null ? null : round(((in - batchIn * (1 - BATCH_DISCOUNT)) * p.input()
                + (out - batchOut * (1 - BATCH_DISCOUNT)) * p.output()) / PER_TOKEN);
        return new ModelLine(name, calls, in, out, cached, usd);
    }

    /** 모델 줄들을 비용이 큰 순으로 정렬하고 합계를 낸다 */
    public static Part sum(List<ModelLine> lines) {
        lines.sort(Comparator.comparing((ModelLine l) -> l.usd() == null ? -1 : l.usd()).reversed());
        long calls = 0, in = 0, out = 0, cached = 0;
        double usd = 0;
        for (ModelLine l : lines) {
            calls += l.calls();
            in += l.inputTokens();
            out += l.outputTokens();
            cached += l.cachedTokens();
            if (l.usd() != null) usd += l.usd();
        }
        return new Part(calls, in, out, cached, round(usd), List.copyOf(lines));
    }

    /** 소수점 넷째 자리(0.0001달러)까지 */
    public static double round(double usd) {
        return Math.round(usd * 10_000) / 10_000.0;
    }
}
