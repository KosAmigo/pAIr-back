package com.pair.domain.scoring.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptRepository;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.ItemResult;
import com.pair.infra.ai.ModelClient;

/**
 * 채점이 끝날 때 값싼 모델을 한 번 불러, 리포트에 얹을 문장을 만든다. 자가진단 응시는 코칭 문장(역량별 한 것/왜 중요/다음엔, 키울 점 이유와 연습),
 * 실전 응시는 기업 담당자용 강점·위험 한 줄. 실패해도 채점은 막지 않고 그 칸만 비운다(예외를 던지지 않는다).
 * 리포트 JSON 에 coachingText / evaluationText 로 저장하고, 읽을 때 ReportCoachingService·ReportEvaluationService 가 꺼내 쓴다.
 */
@Service
@Slf4j
public class ReportNarrativeService {

    public record CoachItem(String competency, String did, String why, String next, String reason, List<String> practice) {}

    public record CoachOutput(List<CoachItem> items) {}

    public record StrengthLine(String competency, String strength) {}

    public record EvaluationOutput(List<String> strengths, List<String> risks, List<StrengthLine> byCompetency) {}

    static final String COACH_SYSTEM = """
            당신은 AI 활용 역량 평가 결과를 응시자 본인에게 알려 주는 코치입니다.
            입력으로 받은 채점 결과만 보고, 역량(key)마다 아래 칸을 JSON 으로 만드세요. 입력에 나온 역량 key 를 모두 한 번씩 씁니다.
            - competency: 입력의 역량 key 그대로
            - did: 이번에 한 것. 한 문장
            - why: 그것이 왜 중요한지. 한 문장
            - next: 다음에는 어떻게 하면 좋은지. 실제로 할 수 있는 행동 한 문장
            - reason: 이 역량을 키우면 좋은 이유. 한 문장
            - practice: 이 역량에서 감점된 체크를 바탕으로 한 구체적인 연습 행동 2~3개(문자열 목록). 감점이 없으면 이 역량을 더 다듬는 행동 2개
            규칙:
            - 입력에 없는 사실은 지어내지 않습니다.
            - 점수 숫자를 늘어놓지 않습니다.
            - 응시자에게 말하는 쉬운 존댓말(~했어요, ~해 보세요)로 씁니다.
            - 문장마다 한국어로 60자 안팎으로 짧게 씁니다.
            """;

    static final String EVALUATION_SYSTEM = """
            당신은 AI 활용 역량 평가 결과를 기업 채용 담당자에게 알려 주는 분석가입니다.
            입력으로 받은 채점 결과만 보고, 이 응시자의 강점과 위험을 JSON 으로 만드세요.
            - strengths: 강점 1~2개. 한 줄씩
            - risks: 위험(채용 담당자가 조심해서 볼 점) 1~2개. 한 줄씩. 감점이 없으면 빈 목록
            - byCompetency: 응시자 본인에게 보여 줄 역량별 강점. 입력의 역량 key(competency)마다 잘한 점 한 줄(strength).
              응시자에게 말하듯 쉬운 존댓말(~했어요)로 쓰고, 감점이나 아쉬운 점, 순위, 점수는 쓰지 않습니다. 잘한 점이 없는 역량은 빼도 됩니다.
            규칙:
            - 입력에 없는 사실은 지어내지 않습니다.
            - 응시자 이름이나 회사 이름을 쓰지 않고, 점수 숫자를 늘어놓지 않습니다.
            - 담당자에게 알리는 간결한 존댓말(~합니다, ~했습니다)로 씁니다.
            - 한 줄은 한국어로 60자 안팎으로 짧게 씁니다.
            """;

    private final ModelClient models;
    private final AttemptRepository attempts;
    private final boolean enabled;
    private final String model;

    public ReportNarrativeService(ModelClient models, AttemptRepository attempts,
                                  @Value("${pair.report-summary.enabled:true}") boolean enabled,
                                  @Value("${pair.report-summary.model:claude-haiku-5-5}") String model) {
        this.models = models;
        this.attempts = attempts;
        this.enabled = enabled;
        this.model = model;
    }

    /** 응시 종류에 맞는 문장을 리포트에 넣는다. 어떤 경우에도 예외를 던지지 않는다 */
    public void attach(Map<String, Object> report, long attemptId) {
        if (!enabled) return;
        try {
            Attempt a = attempts.findById(attemptId).orElse(null);
            if (a == null) return;
            if (a.getMode() == Attempt.Mode.SELF) attachCoaching(report);
            else attachEvaluation(report);
        } catch (RuntimeException e) {
            log.warn("리포트 문장을 만들지 못해 비워 둡니다: {}", e.toString());
        }
    }

    @SuppressWarnings("unchecked")
    private void attachCoaching(Map<String, Object> report) {
        List<ItemResult> items = (List<ItemResult>) report.get("items");
        ModelClient.Result<CoachOutput> r = models.json(model, COACH_SYSTEM, null, buildInput(report), CoachOutput.class, 2500, null,
                ModelClient.CacheHint.OFF);
        Map<String, Object> text = coachingText(r.value(), items.stream().map(ItemResult::key).collect(Collectors.toSet()));
        if (text.isEmpty()) {
            log.warn("코칭 문장 형식이 올바르지 않아 비워 둡니다");
            return;
        }
        report.put("coachingText", text);
        report.put("narrativeUsage", usage(r));
    }

    /** 모델 출력에서 문장이 모두 있는 역량만 골라 역량 key → 문장 칸으로 만든다. 없는 key 나 빈 칸은 버린다 */
    static Map<String, Object> coachingText(CoachOutput out, Set<String> keys) {
        Map<String, Object> text = new LinkedHashMap<>();
        if (out == null || out.items() == null) return text;
        for (CoachItem c : out.items()) {
            if (c == null || c.competency() == null || !keys.contains(c.competency()) || text.containsKey(c.competency())) continue;
            List<String> practice = c.practice() == null ? List.of()
                    : c.practice().stream().filter(p -> p != null && !p.isBlank()).map(String::strip).limit(3).toList();
            if (blank(c.did()) || blank(c.why()) || blank(c.next()) || blank(c.reason()) || practice.isEmpty()) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("did", c.did().strip());
            m.put("why", c.why().strip());
            m.put("next", c.next().strip());
            m.put("reason", c.reason().strip());
            m.put("practice", practice);
            text.put(c.competency(), m);
        }
        return text;
    }

    @SuppressWarnings("unchecked")
    private void attachEvaluation(Map<String, Object> report) {
        ModelClient.Result<EvaluationOutput> r = models.json(model, EVALUATION_SYSTEM, null, buildInput(report), EvaluationOutput.class, 1200, null,
                ModelClient.CacheHint.OFF);
        EvaluationOutput out = r.value();
        if (out == null) return;
        Map<String, Object> text = new LinkedHashMap<>();
        text.put("strengths", lines(out.strengths()));
        text.put("risks", lines(out.risks()));
        Set<String> keys = ((List<ItemResult>) report.get("items")).stream().map(ItemResult::key).collect(Collectors.toSet());
        Map<String, String> byCompetency = new LinkedHashMap<>();
        if (out.byCompetency() != null) {
            for (StrengthLine s : out.byCompetency()) {
                if (s != null && s.competency() != null && keys.contains(s.competency()) && !blank(s.strength())) {
                    byCompetency.putIfAbsent(s.competency(), s.strength().strip());
                }
            }
        }
        text.put("byCompetency", byCompetency);
        report.put("evaluationText", text);
        report.put("narrativeUsage", usage(r));
    }

    private static List<String> lines(List<String> in) {
        if (in == null) return List.of();
        List<String> out = new ArrayList<>();
        for (String s : in) if (!blank(s) && out.size() < 2) out.add(s.strip());
        return out;
    }

    private Map<String, Object> usage(ModelClient.Result<?> r) {
        return Map.of("model", model, "input", r.inputTokens(), "output", r.outputTokens(), "cachedInput", r.cachedInputTokens());
    }

    /** 모델에게 줄 입력: 과제, 역량(key, 이름) 점수, 감점된 체크(이름, 이유). 응시자 이름은 넣지 않는다 */
    @SuppressWarnings("unchecked")
    static String buildInput(Map<String, Object> report) {
        StringBuilder sb = new StringBuilder();
        sb.append("과제: ").append(report.get("taskTitle")).append(" (종류: ").append(report.get("taskType")).append(")\n");
        List<ItemResult> items = (List<ItemResult>) report.get("items");
        sb.append("\n[역량 key (이름): 점수]\n");
        for (ItemResult it : items) {
            sb.append("- ").append(it.key()).append(" (").append(it.name()).append("): ").append(it.score()).append("/").append(it.max()).append("\n");
        }
        sb.append("\n[감점된 체크]\n");
        boolean any = false;
        for (ItemResult it : items) {
            for (CheckOutcome c : it.checks()) {
                if (c.deducted() <= 0) continue;
                any = true;
                sb.append("- (").append(it.key()).append(") ").append(c.label());
                if (c.reason() != null && !c.reason().isBlank()) sb.append(" / 이유: ").append(c.reason());
                sb.append("\n");
            }
        }
        if (!any) sb.append("(감점 없음)\n");
        return sb.toString();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
