package com.pair.domain.scoring.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.agent.dto.AgentDefinitionDto;
import com.pair.domain.agent.dto.AgentResultDto;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.scoring.dto.AgentShadowDto;
import com.pair.domain.scoring.dto.AgentShadowDto.CheckView;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.CheckVerdict;
import com.pair.global.config.AgentProperties;
import com.pair.global.config.PairProperties;
import com.pair.infra.ai.Judge;

/**
 * 채점 에이전트(grade-judge) 그림자 실행. 대조·재계산이 필요한 판정 항목(기본 C1, C2, J3, P3)을 에이전트가 도구로 응시 기록을 찾아 보며 판정한다.
 * 결과는 점수에 쓰지 않고 리포트(agentShadow)에 남겨 기존 판정과 비교한다. 에이전트가 어떻게 실패해도 예외를 던지지 않는다(채점은 계속된다).
 * 근거(evidence)는 코드가 실제로 있는 것인지 확인하고, 없는 근거만 대고 걸렸다고 한 판정은 기존 규칙대로 NO_EVIDENCE 가 된다.
 */
@Service
public class GradeAgentService {

    public static final String AGENT = "grade-judge";

    private static final Logger log = LoggerFactory.getLogger(GradeAgentService.class);

    /** 에이전트가 낸 판정을 기존 판정과 같은 규칙(ScoringService.combine)으로 처리하려고 쓰는 가짜 채점 모델 */
    private record AgentJudge(String model) implements Judge {
        public String name() {
            return "agent";
        }

        public <T> Result<T> judge(String system, String cachedPrefix, String user, Class<T> type) {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * 근거가 가리킬 수 있는 것들: 대화 턴 번호, 작업 기록(이벤트) 개수, 최종 파일 경로, 후속 질문 개수.
     * 이 응시에 실제로 있는 것만 인정한다.
     */
    public record EvidenceContext(Set<Integer> turns, int eventCount, Set<String> files, int questionCount) {}

    private final AgentRunnerService runner;
    private final AgentDefinitionService definitions;
    private final AgentProperties props;
    private final PairProperties pair;
    private final ObjectMapper json;

    public GradeAgentService(AgentRunnerService runner, AgentDefinitionService definitions, AgentProperties props, PairProperties pair, ObjectMapper json) {
        this.runner = runner;
        this.definitions = definitions;
        this.props = props;
        this.pair = pair;
        this.json = json;
    }

    /** 에이전트가 판정할 항목 코드(설정, 비면 C1 C2 J3 P3) */
    public List<String> checkCodes() {
        return props.shadow().checksOrDefault();
    }

    /** 실제 채점에서 그림자로 돌릴지(pair.agent.grade-shadow.enabled) */
    public boolean enabledByConfig() {
        return props.shadow().enabled();
    }

    /**
     * 에이전트를 돌려 판정한다. 기존 판정과의 비교는 compare() 가 따로 채운다. 어떤 실패도 decided=false 인 결과로 돌려준다.
     *
     * @param attemptRef 도구에 줄 응시 ID (샘플은 sample: 앞머리)
     * @param prefix 과제와 체크 항목(판정 기준 포함)을 적은 글: 기존 판정 프롬프트의 앞부분과 같은 것
     * @param judgeSystem 기존 판정의 시스템 글(프롬프트 버전의 공통 규칙). 에이전트 지침 뒤에 그대로 붙인다
     * @param modelOverride 비면 설정, 그것도 비면 정의 파일의 모델
     */
    public AgentShadowDto run(String attemptRef, String prefix, String judgeSystem, List<Check> checks, EvidenceContext ctx, String modelOverride) {
        String model = null;
        String effort = null;
        try {
            AgentDefinitionDto base = definitions.get(AGENT);
            model = first(modelOverride, props.shadow().model(), base.model());
            effort = first(props.shadow().effort(), base.effort());
            String system = base.systemPrompt() + (judgeSystem == null || judgeSystem.isBlank() ? "" : "\n\n## Grading rules\n" + judgeSystem);
            AgentDefinitionDto def = new AgentDefinitionDto(base.name(), model, effort, base.maxOutputTokens(), base.tools(), base.budget(),
                    schemaFor(base.verdictSchema(), checks), system);
            String codes = String.join(", ", checks.stream().map(Check::code).toList());
            String input = "attemptId: " + attemptRef + "\n(Use this attemptId exactly in every tool call.)\nJudge these checks: " + codes + "\n\n" + prefix;
            AgentResultDto r = runner.run(def, input);
            double cost = cost(model, r.inputTokens(), r.outputTokens());
            if (!r.decided()) {
                return new AgentShadowDto(AGENT, model, effort, r.runId(), false, r.reason(), r.steps(), r.toolCalls(), r.inputTokens(), r.outputTokens(),
                        r.cachedInputTokens(), cost, r.millis(), List.of(), List.of());
            }
            return new AgentShadowDto(AGENT, model, effort, r.runId(), true, null, r.steps(), r.toolCalls(), r.inputTokens(), r.outputTokens(),
                    r.cachedInputTokens(), cost, r.millis(), views(checks, r.verdict(), ctx), List.of());
        } catch (RuntimeException e) {
            log.warn("채점 에이전트 실패(채점은 계속): {} {}", attemptRef, e.toString());
            return failed(model, effort, e);
        }
    }

    /** 실행 밖(대기 시간 초과 등)에서 난 실패를 결과로 만든다 */
    public AgentShadowDto failed(String model, String effort, Throwable e) {
        return new AgentShadowDto(AGENT, model, effort, null, false, e.getClass().getSimpleName() + ": " + e.getMessage(), 0, 0, 0, 0, 0, 0, 0, List.of(), List.of());
    }

    /** 기존 판정 결과(합친 CheckOutcome)를 곁들여 항목마다 감점 여부가 같은지 채운다 */
    public AgentShadowDto compare(AgentShadowDto s, Map<String, CheckOutcome> judged) {
        List<CheckView> out = new ArrayList<>();
        for (CheckView v : s.checks()) {
            CheckOutcome j = judged.get(v.code());
            if (j == null) {
                out.add(v);
                continue;
            }
            boolean agree = "DEDUCTED".equals(v.status()) == (j.deducted() > 0);
            out.add(new CheckView(v.code(), v.status(), v.violated(), v.deducted(), v.evidence(), v.droppedEvidence(), v.reason(), j.status(), j.deducted(), agree));
        }
        return new AgentShadowDto(s.agent(), s.model(), s.effort(), s.runId(), s.decided(), s.reason(), s.steps(), s.toolCalls(), s.inputTokens(),
                s.outputTokens(), s.cachedInputTokens(), s.costUsd(), s.millis(), out, s.notes());
    }

    // ── 판정 읽기 ─────────────────────────

    List<CheckView> views(List<Check> checks, JsonNode verdict, EvidenceContext ctx) {
        Map<String, JsonNode> byCode = new LinkedHashMap<>();
        for (JsonNode v : verdict.path("verdicts")) byCode.putIfAbsent(v.path("code").asText(), v);
        List<CheckView> out = new ArrayList<>();
        for (Check c : checks) {
            JsonNode v = byCode.get(c.code());
            if (v == null) {
                out.add(new CheckView(c.code(), "MISSING", false, 0, List.of(), List.of(), "에이전트가 이 항목을 판정하지 않음", null, 0, false));
                continue;
            }
            List<String> given = new ArrayList<>();
            v.path("evidence").forEach(e -> given.add(e.asText()));
            List<String> ok = new ArrayList<>();
            List<String> dropped = new ArrayList<>();
            for (String e : given) (resolves(e, ctx) ? ok : dropped).add(e);
            boolean violated = v.path("violated").asBoolean();
            CheckVerdict cv = new CheckVerdict(c.code(), violated, v.path("count").asInt(0), ok, v.path("reason").asText(""));
            CheckOutcome o = ScoringService.combine(c, Map.of(new AgentJudge("agent"), Map.of(c.code(), cv)));
            out.add(new CheckView(c.code(), o.status(), violated, o.deducted(), ok, dropped, cv.reason(), null, 0, false));
        }
        return out;
    }

    /** 정의 파일의 판정 스키마에서 code 의 가능한 값을 이번에 판정할 항목들로 맞춘다 */
    private ObjectNode schemaFor(JsonNode schema, List<Check> checks) {
        ObjectNode copy = schema.deepCopy();
        JsonNode code = copy.path("properties").path("verdicts").path("items").path("properties").path("code");
        if (code instanceof ObjectNode o) {
            ArrayNode en = json.createArrayNode();
            checks.forEach(c -> en.add(c.code()));
            o.set("enum", en);
        }
        return copy;
    }

    // ── 근거 확인 ─────────────────────────

    private static final Pattern TURN = Pattern.compile("(?<![A-Za-z0-9])#?T(\\d{1,3})(?![A-Za-z0-9])");
    private static final Pattern EVENT = Pattern.compile("(?i)(?<![A-Za-z])event\\s*#?\\[?(\\d+)\\]?|(?<![A-Za-z0-9])\\[(\\d+)\\]");
    private static final Pattern QUESTION = Pattern.compile("(?<![A-Za-z0-9])Q(\\d{1,2})(?![A-Za-z0-9])");

    /**
     * 근거 한 줄이 실제로 있는 것을 가리키는지. 대화 턴(#T03 또는 T03), 작업 기록(event 12 또는 [12]), 후속 질문(Q2), 최종 파일 경로를 알아본다.
     * 가리키는 것이 하나도 없거나, 하나라도 없는 것(없는 턴 번호, 개수를 넘는 이벤트 번호)을 가리키면 인정하지 않는다.
     */
    static boolean resolves(String item, EvidenceContext ctx) {
        if (item == null || item.isBlank()) return false;
        boolean any = false;
        Matcher m = TURN.matcher(item);
        while (m.find()) {
            any = true;
            if (!ctx.turns().contains(Integer.parseInt(m.group(1)))) return false;
        }
        m = EVENT.matcher(item);
        while (m.find()) {
            any = true;
            int idx = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2));
            if (idx >= ctx.eventCount()) return false;
        }
        m = QUESTION.matcher(item);
        while (m.find()) {
            any = true;
            int q = Integer.parseInt(m.group(1));
            if (q < 1 || q > ctx.questionCount()) return false;
        }
        for (String f : ctx.files()) {
            if (item.contains(f)) return true;
        }
        return any;
    }

    /** 응시 기록에서 근거 확인에 필요한 것을 모은다 */
    public static EvidenceContext context(List<Integer> turnNumbers, int eventCount, Set<String> files, int questionCount) {
        return new EvidenceContext(new LinkedHashSet<>(turnNumbers), eventCount, files, questionCount);
    }

    // ── 도우미 ─────────────────────────

    private double cost(String model, long in, long out) {
        PairProperties.Price p = pair.pricing() == null ? null : pair.pricing().get(model);
        return p == null ? 0 : Math.round((in * p.input() + out * p.output()) / 1_000_000.0 * 1e6) / 1e6;
    }

    private static String first(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }
}
