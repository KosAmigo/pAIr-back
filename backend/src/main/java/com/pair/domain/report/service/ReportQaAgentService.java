package com.pair.domain.report.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.agent.dto.AgentBudgetDto;
import com.pair.domain.agent.dto.AgentDefinitionDto;
import com.pair.domain.agent.dto.AgentResultDto;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.report.dto.ReportQaCitationDto;
import com.pair.domain.report.dto.ReportQaMaterialDto;
import com.pair.domain.report.dto.ReportQaResponse;
import com.pair.global.config.ReportQaProperties;

/**
 * 관리자 질문에 채점 결과와 과제에서 인용해 답한다(설계 pAIr-docs 설계/리포트_근거_질문_에이전트.md).
 * 인용 검증은 코드가 한다: 답에 든 인용(citations, 「 」 문구)이 도구 결과 원문에 글자 그대로 있어야 하고, 없으면 러너의 판정 검문이
 * 거절해 모델이 고쳐 다시 내게 한다. 그래도 못 맞추면 FAILED(지어낸 인용은 응답에 절대 나가지 않는다).
 * 어떤 경우에도 예외를 던지지 않는다
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ReportQaAgentService {

    static final String AGENT = "report-qa";
    static final String NO_EVIDENCE_PREFIX = "근거 없음";
    /** 이보다 짧은 인용(공백 뺀 글자)은 아무 글에나 들어 있어 근거로 치지 않는다 */
    static final int MIN_QUOTE_CHARS = 3;
    private static final int MAX_CITATIONS = 5;
    private static final Pattern BRACKET_QUOTE = Pattern.compile("「([^」]*)」");

    private final AgentRunnerService runner;
    private final AgentDefinitionService definitions;
    private final ReportQaProperties props;

    public ReportQaResponse ask(ReportQaMaterialDto m, String question) {
        return ask(m, question, props.modelOrDefault(), props.effortOrLow());
    }

    /** 모델을 바꿔 돌린다(평가용). 모델은 claude-* 여야 한다 */
    public ReportQaResponse ask(ReportQaMaterialDto m, String question, String model, String effort) {
        try {
            AgentDefinitionDto base = definitions.get(AGENT);
            AgentBudgetDto budget = new AgentBudgetDto(props.maxStepsOr(), props.maxToolCallsOr(), props.maxTokensOr(), props.maxSecondsOr());
            AgentDefinitionDto def = new AgentDefinitionDto(base.name(), model, effort, props.maxOutputTokensOr(), base.tools(), budget, base.verdictSchema(), base.systemPrompt(), base.toolsets());
            AgentRunnerService.RunOptions opts = new AgentRunnerService.RunOptions(ReportQaToolService.tools(m), null, null, null, null)
                    .withToolsets(ReportQaToolService.TOOLSETS).withVerdictGate(v -> refusal(m, v));
            AgentResultDto r = runner.run(def, "[Administrator question]\n" + question.strip() + "\n\nOpen the report sources with the tools, then call submit_verdict.", opts);
            if (!r.decided()) return failed(r, r.reason(), model);
            return answered(r, m, model);
        } catch (RuntimeException e) {
            log.warn("리포트 근거 질문 에이전트 실패: {}", e.toString());
            return ReportQaResponse.failed("agent failed: " + e.getMessage(), model);
        }
    }

    /** 판정 검문: 거절 글을 돌려주면 러너가 그 글을 모델에게 돌려 고치게 한다. null 이면 통과 */
    static String refusal(ReportQaMaterialDto m, JsonNode v) {
        boolean found = v.path("found").asBoolean();
        List<String> bad = new ArrayList<>();
        int checked = 0;
        for (JsonNode c : v.path("citations")) {
            String quote = c.path("quote").asText();
            if (quoted(m, c.path("source").asText(), quote)) checked++;
            else bad.add(quote);
        }
        Matcher b = BRACKET_QUOTE.matcher(v.path("answer").asText());
        while (b.find()) {
            if (!quotedAnywhere(m, b.group(1))) bad.add(b.group(1));
        }
        if (!bad.isEmpty()) return "These quotes are not found character for character in the tool output: " + String.join(" || ", bad)
                + ". Copy one continuous piece of text exactly as the tool printed it, or drop the claim.";
        if (found && checked == 0) return "found = true needs at least one citation copied from the tool output. If the sources do not contain the answer, set found = false and start the answer with 근거 없음.";
        if (!found && !v.path("answer").asText().strip().startsWith(NO_EVIDENCE_PREFIX)) return "When found = false the answer must start with 근거 없음.";
        return null;
    }

    private ReportQaResponse answered(AgentResultDto r, ReportQaMaterialDto m, String model) {
        JsonNode v = r.verdict();
        boolean found = v.path("found").asBoolean();
        List<ReportQaCitationDto> kept = new ArrayList<>();
        for (JsonNode c : v.path("citations")) {
            String source = c.path("source").asText().strip();
            String quote = c.path("quote").asText();
            // 러너의 검문을 지났으므로 모두 확인된 인용이지만, 응답에 나가기 직전에 한 번 더 같은 확인을 한다
            if (quoted(m, source, quote) && kept.size() < MAX_CITATIONS) kept.add(new ReportQaCitationDto(source, quote));
        }
        String answer = v.path("answer").asText().strip();
        if (found && kept.isEmpty()) return failed(r, "no verified citation", model);
        return new ReportQaResponse(found ? ReportQaResponse.ANSWERED : ReportQaResponse.NO_EVIDENCE, answer, found ? kept : List.of(), null, r.runId(), model,
                r.inputTokens(), r.outputTokens(), r.steps(), r.toolCalls(), r.millis());
    }

    private static ReportQaResponse failed(AgentResultDto r, String reason, String model) {
        return new ReportQaResponse(ReportQaResponse.FAILED, "답을 만들지 못했습니다.", List.of(), reason, r.runId(), model,
                r.inputTokens(), r.outputTokens(), r.steps(), r.toolCalls(), r.millis());
    }

    static boolean quoted(ReportQaMaterialDto m, String source, String quote) {
        String q = ReportQaToolService.squash(quote);
        String text = ReportQaToolService.text(m, source);
        return q.length() >= MIN_QUOTE_CHARS && text != null && ReportQaToolService.squash(text).contains(q);
    }

    private static boolean quotedAnywhere(ReportQaMaterialDto m, String quote) {
        return quoted(m, ReportQaToolService.SCORES, quote) || quoted(m, ReportQaToolService.TASK, quote);
    }
}
