package com.pair.domain.scoring.service;

import java.util.ArrayList;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.agent.dto.AgentBudgetDto;
import com.pair.domain.agent.dto.AgentDefinitionDto;
import com.pair.domain.agent.dto.AgentResultDto;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.scoring.dto.SplitCaseDto;
import com.pair.domain.scoring.dto.SplitMaterialDto;
import com.pair.domain.scoring.dto.SplitResultDto;
import com.pair.domain.scoring.dto.SplitVoteDto;
import com.pair.global.config.SplitAgentProperties;

/**
 * 4표가 갈린 체크 하나를 에이전트가 기록을 직접 열어 정한다(설계 pAIr-docs 설계/채점_판정_갈림_에이전트.md). 모델과 예산은 설정(pair.scoring.split-agent)을 따른다.
 * 후처리는 코드가 한다: 인용이 출처 글에 글자 그대로 있어야 하고(없으면 버림), "보임"인데 확인된 인용이 하나도 없으면 판정 없음이다.
 * 어떤 경우에도 예외를 던지지 않는다(실패는 decided=false, 호출한 쪽이 가중 투표 결과를 쓴다)
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class SplitJudgeAgentService {

    static final String AGENT = "judge-split";
    /** 이보다 짧은 인용(공백 뺀 글자)은 아무 글에나 들어 있어 근거로 치지 않는다 */
    static final int MIN_QUOTE_CHARS = 4;
    private static final int MAX_EVIDENCE = 3;

    private final AgentRunnerService runner;
    private final AgentDefinitionService definitions;
    private final SplitAgentProperties props;

    public SplitResultDto investigate(SplitCaseDto c, SplitMaterialDto m) {
        String model = props.modelOrDefault();
        String effort = props.effortOrMedium();
        try {
            AgentDefinitionDto base = definitions.get(AGENT);
            AgentBudgetDto budget = new AgentBudgetDto(props.maxStepsOr(), props.maxToolCallsOr(), props.maxTokensOr(), props.maxSecondsOr());
            AgentDefinitionDto def = new AgentDefinitionDto(base.name(), model, effort, props.maxOutputTokensOr(), base.tools(), budget, base.verdictSchema(), base.systemPrompt(), base.toolsets());
            AgentResultDto r = runner.run(def, input(c, props.showVotesOrFalse()), new AgentRunnerService.RunOptions(SplitToolService.tools(m), null, null, null, null).withToolsets(SplitToolService.toolsets(m)));
            if (!r.decided()) return new SplitResultDto(false, null, null, List.of(), 0, r.reason(), r.inputTokens(), r.outputTokens(), r.steps(), r.toolCalls(), r.millis(), r.runId(), model, effort);
            return checked(r, m, model, effort);
        } catch (com.pair.domain.taskgen.exception.JobCanceledException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("판정 갈림 조사 에이전트 실패 ({} {}): {}", c.attemptId(), c.code(), e.toString());
            return SplitResultDto.failed("agent failed: " + e.getMessage(), model, effort);
        }
    }

    /** 첫 글: 과제 맥락과 판정 기준, 갈린 표(이유와 근거). 기록 본문은 도구로 연다 */
    static String input(SplitCaseDto c, boolean showVotes) {
        StringBuilder sb = new StringBuilder(c.context()).append("\n\n[Check to settle] ").append(c.code()).append(": ").append(c.label())
                .append(c.hint() == null || c.hint().isBlank() ? "" : "\n  판정 기준: " + c.hint())
                .append(c.penalty() ? "\nThis is a penalty check: shown means the penalty condition applies." : "").append('\n');
        if (showVotes) {
            sb.append("\n[Judge votes: leads only]\n");
            for (SplitVoteDto v : c.votes()) {
                sb.append("- ").append(v.judge()).append(" (").append(v.model()).append("): ").append(v.shown() ? "shown" : "not shown")
                        .append(v.evidence().isEmpty() ? "" : ", cited " + String.join(", ", v.evidence())).append(". ").append(v.reason() == null ? "" : v.reason()).append('\n');
            }
        } else {
            sb.append("\nThe judges disagreed on this check. Decide from the record alone.\n");
        }
        return sb.append("\nOpen the record with the tools, then call submit_verdict.").toString();
    }

    private SplitResultDto checked(AgentResultDto r, SplitMaterialDto m, String model, String effort) {
        JsonNode v = r.verdict();
        boolean shown = v.path("shown").asBoolean();
        List<String> kept = new ArrayList<>();
        int dropped = 0;
        for (JsonNode e : v.path("evidence")) {
            String source = e.path("source").asText().strip();
            if (!quoted(m, source, e.path("quote").asText())) {
                dropped++;
                continue;
            }
            String label = label(source);
            if (kept.size() < MAX_EVIDENCE && !kept.contains(label)) kept.add(label);
        }
        String reason = v.path("reason").asText();
        if (shown && kept.isEmpty()) {
            return new SplitResultDto(false, null, reason, List.of(), dropped, "no evidence quote was found in the record", r.inputTokens(), r.outputTokens(), r.steps(), r.toolCalls(), r.millis(), r.runId(), model, effort);
        }
        return new SplitResultDto(true, shown, reason, kept, dropped, null, r.inputTokens(), r.outputTokens(), r.steps(), r.toolCalls(), r.millis(), r.runId(), model, effort);
    }

    static boolean quoted(SplitMaterialDto m, String source, String quote) {
        String q = SplitToolService.squash(quote);
        String text = SplitToolService.text(m, source);
        return q.length() >= MIN_QUOTE_CHARS && text != null && SplitToolService.squash(text).contains(q);
    }

    /** 대화 턴 출처는 리포트의 근거 표기(#T03)로 통일한다 */
    static String label(String source) {
        java.util.regex.Matcher t = SplitToolService.TURN.matcher(source);
        return t.matches() ? "#T" + ScoringService.pad(Integer.parseInt(t.group(1))) : source;
    }
}
