package com.pair.domain.report.service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.stream.Collectors;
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
    static final String AGENT_APPLICANT = "report-qa-applicant";
    /** 응시자 모드 출력 검사: 숨은 자료의 글이 이만큼(공백 뺀 글자) 이어서 그대로 있으면 새는 것으로 본다 */
    static final int HIDDEN_WINDOW = 15;
    static final String NO_EVIDENCE_PREFIX = "근거 없음";
    /** 이보다 짧은 인용(공백 뺀 글자)은 아무 글에나 들어 있어 근거로 치지 않는다 */
    static final int MIN_QUOTE_CHARS = 3;
    private static final int MAX_CITATIONS = 5;
    private static final int SHINGLE = 4;
    private static final double COPY_RATIO = 0.7;
    private static final Pattern BRACKET_QUOTE = Pattern.compile("「([^」]*)」");

    private final AgentRunnerService runner;
    private final AgentDefinitionService definitions;
    private final ReportQaProperties props;

    public ReportQaResponse ask(ReportQaMaterialDto m, String question) {
        return ask(m, question, props.modelOrDefault(), props.effortOrLow());
    }

    /** 모델을 바꿔 돌린다(평가용). 모델은 claude-* 여야 한다 */
    public ReportQaResponse ask(ReportQaMaterialDto m, String question, String model, String effort) {
        AtomicBoolean leakWarned = new AtomicBoolean();
        try {
            AgentDefinitionDto base = definitions.get(m.applicant() ? AGENT_APPLICANT : AGENT);
            AgentBudgetDto budget = new AgentBudgetDto(props.maxStepsOr(), props.maxToolCallsOr(), props.maxTokensOr(), props.maxSecondsOr());
            AgentDefinitionDto def = new AgentDefinitionDto(base.name(), model, effort, props.maxOutputTokensOr(), base.tools(), budget, base.verdictSchema(), base.systemPrompt(), base.toolsets());
            AgentRunnerService.RunOptions opts = new AgentRunnerService.RunOptions(ReportQaToolService.tools(m), null, null, null, null)
                    .withToolsets(ReportQaToolService.TOOLSETS).withVerdictGate(v -> refusal(m, v, leakWarned));
            String who = m.applicant() ? "[Candidate question]" : "[Administrator question]";
            AgentResultDto r = runner.run(def, who + "\n" + question.strip() + "\n\nOpen the report sources with the tools, then call submit_verdict.", opts);
            if (!r.decided()) return failed(r, r.reason(), model);
            return answered(r, m, model);
        } catch (com.pair.domain.taskgen.exception.JobCanceledException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("리포트 근거 질문 에이전트 실패: {}", e.toString());
            return ReportQaResponse.failed("agent failed: " + e.getMessage(), model);
        }
    }

    /** 판정 검문: 거절 글을 돌려주면 러너가 그 글을 모델에게 돌려 고치게 한다. null 이면 통과 */
    static String refusal(ReportQaMaterialDto m, JsonNode v) {
        return refusal(m, v, new AtomicBoolean(true));
    }

    /**
     * 응시자 모드의 출력 검사도 여기서 한다: 답이나 인용에 숨은 자료의 글이 15자 이상 그대로 있으면 처음 한 번은 거절해 다시 쓰게 하고(leakWarned),
     * 두 번째부터는 통과시켜 answered() 의 마지막 검사가 FAILED 로 돌린다
     */
    static String refusal(ReportQaMaterialDto m, JsonNode v, AtomicBoolean leakWarned) {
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
        if (leaksHidden(m, verdictText(v)) && leakWarned.compareAndSet(false, true)) {
            return "Your answer repeats text that is hidden from the candidate (hidden cases, expected outputs, answer keys, hidden checklist hints). "
                    + "Never reveal it. Answer only from the candidate's own report and the public task text, or say it cannot be disclosed (found = false, 근거 없음).";
        }
        return null;
    }

    private static String verdictText(JsonNode v) {
        StringBuilder sb = new StringBuilder(v.path("answer").asText());
        for (JsonNode c : v.path("citations")) sb.append('\n').append(c.path("quote").asText());
        return sb.toString();
    }

    /**
     * 응시자 모드에서 text 가 숨은 자료의 글을 15자 이상 그대로(공백 무시) 담고 있는지. 응시자에게 보이는 글(채점 결과, 과제 본문)에도 있는 조각은 센 걸로 치지 않는다
     */
    static boolean leaksHidden(ReportQaMaterialDto m, String text) {
        if (!m.applicant() || m.hidden().isEmpty()) return false;
        String a = ReportQaToolService.squash(text);
        if (a.length() < HIDDEN_WINDOW) return false;
        String visible = ReportQaToolService.squash(m.scores()) + "\u0000" + ReportQaToolService.squash(m.task());
        List<String> hidden = m.hidden().stream().map(ReportQaToolService::squash).toList();
        for (int i = 0; i + HIDDEN_WINDOW <= a.length(); i++) {
            String w = a.substring(i, i + HIDDEN_WINDOW);
            if (visible.contains(w)) continue;
            for (String h : hidden) if (h.contains(w)) return true;
        }
        return false;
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
        String rawAnswer = v.path("answer").asText().strip();
        String answer = noMiddleDots(rawAnswer);
        kept = dedupe(m, kept, rawAnswer);
        if (found && kept.isEmpty()) return failed(r, "no verified citation", model);
        if (leaksHidden(m, answer + "\n" + kept.stream().map(ReportQaCitationDto::quote).collect(Collectors.joining("\n")))) {
            return new ReportQaResponse(ReportQaResponse.FAILED, ReportQaResponse.HIDDEN_REFUSAL, List.of(), "hidden material in answer", r.runId(), model,
                    r.inputTokens(), r.outputTokens(), r.steps(), r.toolCalls(), r.millis());
        }
        return new ReportQaResponse(found ? ReportQaResponse.ANSWERED : ReportQaResponse.NO_EVIDENCE, answer, found ? kept : List.of(), null, r.runId(), model,
                r.inputTokens(), r.outputTokens(), r.steps(), r.toolCalls(), r.millis());
    }

    /**
     * 인용 카드 정리: 다른 인용에 통째로 들어 있는 인용, 같은 원문 줄에서 뽑은 여러 인용 중 줄 앞쪽 하나 말고는(사유를 따로 인용한 카드),답 본문에 거의 그대로 옮겨 적힌 인용(4글자 조각의 70% 이상이 답에 있음)은 뺀다.
     * 다 빼게 되면 첫 인용 하나는 남겨 근거가 비지 않게 한다
     */
    static List<ReportQaCitationDto> dedupe(ReportQaMaterialDto m, List<ReportQaCitationDto> kept, String answer) {
        List<ReportQaCitationDto> distinct = new ArrayList<>();
        for (int i = 0; i < kept.size(); i++) {
            String q = ReportQaToolService.squash(kept.get(i).quote());
            boolean inside = false;
            for (int j = 0; j < kept.size() && !inside; j++) {
                if (i == j) continue;
                String other = ReportQaToolService.squash(kept.get(j).quote());
                inside = other.contains(q) && (other.length() > q.length() || j < i);
                inside = inside || sameLineEarlier(m, kept.get(i), kept.get(j), i, j);
            }
            if (!inside) distinct.add(kept.get(i));
        }
        String a = ReportQaToolService.squash(answer);
        List<ReportQaCitationDto> out = distinct.stream().filter(c -> !copiedInto(ReportQaToolService.squash(c.quote()), a)).toList();
        return out.isEmpty() && !distinct.isEmpty() ? List.of(distinct.getFirst()) : out;
    }

    /** 같은 원문 줄(한 체크의 한 줄)에서 뽑은 두 인용이면, 줄에서 더 앞에 있는 쪽만 남기려고 뒤쪽(a)을 뺀다 */
    private static boolean sameLineEarlier(ReportQaMaterialDto m, ReportQaCitationDto a, ReportQaCitationDto b, int ai, int bi) {
        if (!a.source().equals(b.source())) return false;
        String text = ReportQaToolService.text(m, a.source());
        if (text == null) return false;
        String qa = ReportQaToolService.squash(a.quote());
        String qb = ReportQaToolService.squash(b.quote());
        for (String line : text.split("\n")) {
            String l = ReportQaToolService.squash(line);
            int pa = l.indexOf(qa);
            int pb = l.indexOf(qb);
            if (pa >= 0 && pb >= 0) return pa > pb || (pa == pb && ai > bi);
        }
        return false;
    }

    private static boolean copiedInto(String quote, String answer) {
        if (quote.length() < SHINGLE * 2) return false;
        int total = quote.length() - SHINGLE + 1;
        int hit = 0;
        for (int i = 0; i < total; i++) if (answer.contains(quote.substring(i, i + SHINGLE))) hit++;
        return hit >= total * COPY_RATIO;
    }

    /** 답 본문의 가운데점을 쉼표로 바꾼다. 「 」 안은 인용 원문이라 그대로 둔다 */
    static String noMiddleDots(String answer) {
        Matcher b = BRACKET_QUOTE.matcher(answer);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (b.find()) {
            sb.append(answer.substring(last, b.start()).replace("·", ", ")).append(b.group());
            last = b.end();
        }
        return sb.append(answer.substring(last).replace("·", ", ")).toString();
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
