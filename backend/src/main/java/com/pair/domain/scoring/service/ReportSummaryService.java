package com.pair.domain.scoring.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.pair.domain.scoring.service.ScoringService.ItemResult;
import com.pair.infra.ai.ModelClient;

/**
 * 결과 리포트 맨 위에 보여 줄 3줄 요약(잘한 점, 아쉬운 점, 다음에 해 볼 것)을 채점이 끝날 때 한 번 만든다.
 * 값싼 모델을 한 번 부르고, 실패해도 채점은 막지 않는다(요약 없이 저장). 토큰은 리포트 summaryUsage 에 따로 남긴다.
 */
@Service
@Slf4j
public class ReportSummaryService {

    public record SummaryOutput(String strength, String weakness, String next) {}

    /** 요약 출력 한도. 600 은 Haiku 가 한도를 다 써 빈 응답이 온 적이 있다 */
    static final int SUMMARY_MAX_TOKENS = 1500;

    static final String SYSTEM = """
            당신은 AI 활용 역량 평가 결과를 응시자에게 알려 주는 안내자입니다.
            입력으로 받은 채점 결과만 보고, 응시자에게 말하듯 3문장 요약을 JSON으로 만드세요.
            - strength: 잘한 점. 가장 잘한 역량과 그 근거를 한 문장으로.
            - weakness: 아쉬운 점. 상태가 NOT_SHOWN, DEDUCTED 인 체크 중 가장 큰 부분과 그 이유를 한 문장으로. 그런 체크가 없으면 "더 다듬을 점"을 한 문장으로.
            - next: 다음에 해 볼 것. 실제로 할 수 있는 행동 하나를 한 문장으로. 예: "AI 답을 실행 결과와 맞춰 본 뒤 제출해 보세요".
            규칙:
            - 입력에 없는 사실은 지어내지 않습니다.
            - 점수 숫자를 늘어놓지 않습니다.
            - 응시자에게 말하는 쉬운 존댓말(~했어요, ~해 보세요)로 씁니다.
            - 각 문장은 한국어로 60자 안팎으로 짧게 씁니다.
            """ + ReportFactsService.STATUS_RULES;

    private final ModelClient models;
    private final boolean enabled;
    private final String model;

    public ReportSummaryService(ModelClient models,
                                @Value("${pair.report-summary.enabled:true}") boolean enabled,
                                @Value("${pair.report-summary.model:claude-haiku-5-5}") String model) {
        this.models = models;
        this.enabled = enabled;
        this.model = model;
    }

    /**
     * 리포트에 summary(와 summaryUsage)를 넣는다. 꺼져 있거나, 모델 호출이 실패하거나, 형식이 틀리면 아무것도 넣지 않는다.
     * 어떤 경우에도 예외를 던지지 않는다.
     */
    public void attach(Map<String, Object> report) {
        if (!enabled) return;
        try {
            String user = buildInput(report);
            NarrativeGuardService.Checked<SummaryOutput> checked = NarrativeGuardService.generate(models, model, ReportFactsService.facts(report),
                    extra -> models.json(model, SYSTEM, null, user + extra, SummaryOutput.class, SUMMARY_MAX_TOKENS, null, ModelClient.CacheHint.OFF),
                    ReportSummaryService::sentences);
            SummaryOutput s = checked.result().value();
            if (s == null || blank(s.strength()) || blank(s.weakness()) || blank(s.next())) {
                log.warn("리포트 요약 형식이 올바르지 않아 요약 없이 저장합니다");
                return;
            }
            if (!checked.remaining().isEmpty()) {
                // 세 문장이 한 묶음으로 읽혀서 한 문장만 빼면 어색하다. 다시 만들어도 어긋나면 요약 없이 저장한다
                log.warn("리포트 요약이 체크 결과와 어긋나 요약 없이 저장합니다: {}", checked.remaining());
                report.put("summaryGuard", Map.of("regenerated", true, "dropped", checked.remaining().stream().map(NarrativeGuardService.Contradiction::id).toList()));
                return;
            }
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("strength", s.strength().strip());
            summary.put("weakness", s.weakness().strip());
            summary.put("next", s.next().strip());
            report.put("summary", summary);
            long[] t = checked.tokens();
            report.put("summaryUsage", Map.of("model", model, "input", t[0], "output", t[1], "cachedInput", t[2]));
            if (checked.regenerated()) report.put("summaryGuard", Map.of("regenerated", true, "dropped", List.of()));
        } catch (RuntimeException e) {
            log.warn("리포트 요약을 만들지 못해 요약 없이 저장합니다: {}", e.toString());
        }
    }

    private static List<NarrativeGuardService.Sentence> sentences(SummaryOutput s) {
        return List.of(new NarrativeGuardService.Sentence("strength", String.valueOf(s.strength())),
                new NarrativeGuardService.Sentence("weakness", String.valueOf(s.weakness())),
                new NarrativeGuardService.Sentence("next", String.valueOf(s.next())));
    }

    /** 모델에게 줄 입력: 과제, 항목별 점수, 체크별 판정(상태, 받은 점수, 이유, 근거). 문항 점수는 채점 뒤에 정해져 넣지 않는다 */
    @SuppressWarnings("unchecked")
    static String buildInput(Map<String, Object> report) {
        StringBuilder sb = new StringBuilder();
        sb.append("과제: ").append(report.get("taskTitle")).append(" (종류: ").append(report.get("taskType")).append(")\n");
        sb.append("\n[역량 항목별 점수]\n");
        List<ItemResult> items = (List<ItemResult>) report.get("items");
        for (ItemResult it : items) {
            sb.append("- ").append(it.name()).append(": ").append(it.score()).append("/").append(it.max()).append("\n");
        }
        sb.append("\n").append(ReportFactsService.facts(report));
        Object q = report.get("questionScore");
        if (q != null) sb.append("\n[문항 점수]\n").append(q).append("\n");
        return sb.toString();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
