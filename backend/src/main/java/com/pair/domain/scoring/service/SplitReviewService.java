package com.pair.domain.scoring.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import com.pair.domain.scoring.dto.SplitCaseDto;
import com.pair.domain.scoring.dto.SplitMaterialDto;
import com.pair.domain.scoring.dto.SplitResultDto;
import com.pair.domain.scoring.dto.SplitVoteDto;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.JudgeView;
import com.pair.global.config.SplitAgentProperties;

import jakarta.annotation.PreDestroy;

/**
 * 채점에서 4표가 갈린 체크(상태 SPLIT)를 조사 에이전트에게 넘기고 스위치에 따라 결과를 쓴다.
 * off 는 아무것도 안 하고, shadow 는 돌려서 기록만 하고 점수는 기존 가중 투표 결과 그대로, agent 는 에이전트가 정한 경우에만 그 결과로 바꾼다.
 * 에이전트가 판정 없이 끝나거나(예산 초과, 근거 인용 확인 실패, 모델 호출 실패) 응시당 상한을 넘으면 기존 결과를 쓴다
 */
@Service
@RequiredArgsConstructor
public class SplitReviewService {

    /** base 는 가중 투표로 합친 기존 결과(SPLIT), context 는 과제 글과 이 체크의 판정 기준 */
    public record Candidate(Check check, CheckOutcome base, String context) {}

    /** outcome 은 점수에 쓸 결과, log 는 리포트(splitAgent)에 남길 기록 */
    public record Reviewed(CheckOutcome outcome, Map<String, Object> log) {}

    private final SplitJudgeAgentService agent;
    private final SplitAgentProperties props;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    @PreDestroy
    void close() {
        executor.shutdownNow();
    }

    public boolean enabled(boolean dev) {
        return props.enabled(dev);
    }

    public static boolean isSplit(CheckOutcome o) {
        return "SPLIT".equals(o.status());
    }

    /** 에이전트에게 넘길 체크인가: 갈린 체크, 또는 항상 에이전트 목록에 든 심판 체크(건너뜀 제외) */
    public boolean isCandidate(CheckOutcome o, boolean dev) {
        if (isSplit(o)) return true;
        return "JUDGE".equals(o.method()) && !"SKIPPED".equals(o.status()) && props.alwaysChecks(dev).contains(o.code());
    }

    /** 갈린 항목들을 한꺼번에(병렬) 조사한다. 체크 코드 → 결과. 스위치가 off 면 빈 결과 */
    public Map<String, Reviewed> review(String attemptId, List<Candidate> candidates, SplitMaterialDto material) {
        Map<String, Reviewed> out = new LinkedHashMap<>();
        if (!enabled(material.dev()) || candidates.isEmpty()) return out;
        boolean adopt = SplitAgentProperties.AGENT.equals(props.modeOrOff(material.dev()));
        int cap = props.maxCasesPerAttemptOr();
        // 상한을 넘을 때 항상 보내는 체크가 먼저 들어가도록 앞으로 보낸다(나머지 순서는 그대로)
        List<Candidate> ordered = candidates.stream()
                .sorted(java.util.Comparator.comparing((Candidate c) -> !props.alwaysChecks(material.dev()).contains(c.check().code())))
                .toList();
        Map<String, CompletableFuture<Reviewed>> futures = new LinkedHashMap<>();
        for (int i = 0; i < ordered.size(); i++) {
            Candidate c = ordered.get(i);
            SplitCaseDto split = toCase(attemptId, c);
            if (i >= cap) {
                out.put(c.check().code(), new Reviewed(c.base(), log(split, c.base(), SplitResultDto.failed("case cap per attempt (" + cap + ")", props.modelOrDefault(), props.effortOrMedium()), false)));
                continue;
            }
            futures.put(c.check().code(), CompletableFuture.supplyAsync(() -> {
                SplitResultDto r = agent.investigate(split, material);
                boolean use = adopt && r.decided();
                return new Reviewed(use ? adopted(c.check(), c.base(), r) : c.base(), log(split, c.base(), r, use));
            }, executor));
        }
        futures.forEach((code, f) -> out.put(code, f.join()));
        return out;
    }

    static SplitCaseDto toCase(String attemptId, Candidate c) {
        List<SplitVoteDto> votes = new ArrayList<>();
        double total = 0;
        double shownWeight = 0;
        for (JudgeView v : c.base().judges()) {
            boolean shown = v.violated() && v.evidence() != null && !v.evidence().isEmpty();
            double w = v.judge().startsWith("openai") ? AdditiveRubricService.OPENAI_VOTE_WEIGHT : 1.0;
            total += w;
            if (shown) shownWeight += w;
            votes.add(new SplitVoteDto(v.judge(), v.model(), shown, w, v.evidence() == null ? List.of() : v.evidence(), v.reason()));
        }
        Check k = c.check();
        return new SplitCaseDto(attemptId, k.code(), k.label(), k.judgeHint(), AdditiveRubricService.isPenalty(k.code()), k.points(), c.context(), votes, total == 0 ? 0 : shownWeight / total);
    }

    /** 에이전트가 정한 결과로 바꾼다: 가점 체크는 보이면 전체 점수, 아니면 0. 큰 감점은 해당하면 전체 감점, 아니면 0(부분 점수 없음) */
    static CheckOutcome adopted(Check c, CheckOutcome base, SplitResultDto r) {
        boolean shown = Boolean.TRUE.equals(r.shown());
        boolean penalty = AdditiveRubricService.isPenalty(c.code());
        int deducted = penalty ? (shown ? c.points() : 0) : (shown ? 0 : c.points());
        String status = penalty ? (shown ? "DEDUCTED" : "PASSED") : (shown ? "AWARDED" : "NOT_SHOWN");
        return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), deducted, status, r.evidence(), "갈림 조사: " + r.reason(), base.judges());
    }

    private static Map<String, Object> log(SplitCaseDto split, CheckOutcome base, SplitResultDto r, boolean adopted) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", split.code());
        m.put("baseStatus", base.status());
        m.put("baseDeducted", base.deducted());
        m.put("weightedRatio", Math.round(split.weightedRatio() * 1000) / 1000.0);
        m.put("weightedShown", split.weightedShown());
        m.put("decided", r.decided());
        m.put("shown", r.shown());
        m.put("adopted", adopted);
        m.put("reason", r.reason());
        m.put("evidence", r.evidence());
        m.put("droppedQuotes", r.dropped());
        m.put("undecided", r.undecided());
        m.put("model", r.model());
        m.put("effort", r.effort());
        m.put("inputTokens", r.inputTokens());
        m.put("outputTokens", r.outputTokens());
        m.put("steps", r.steps());
        m.put("toolCalls", r.toolCalls());
        m.put("millis", r.millis());
        m.put("runId", r.runId());
        return m;
    }
}
