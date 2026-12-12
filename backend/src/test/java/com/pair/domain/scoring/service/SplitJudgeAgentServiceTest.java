package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.scoring.dto.SplitCaseDto;
import com.pair.domain.scoring.dto.SplitMaterialDto;
import com.pair.domain.scoring.dto.SplitVoteDto;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.domain.scoring.service.ScoringService.JudgeView;
import com.pair.global.config.SplitAgentProperties;
import com.pair.infra.ai.AiUnavailableException;
import com.pair.infra.ai.ModelClient;

/** 가짜 모델로 갈림 조사 에이전트를 돈다: 도구, 인용 확인, 예산 초과, 스위치별 결과 바꾸기, 응시당 상한, 모델과 effort 설정 */
class SplitJudgeAgentServiceTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final Instant START = Instant.parse("2026-12-10T00:00:00Z");

    Deque<ModelClient.StepResult> script;
    AgentRunnerService runner;

    @BeforeEach
    void setUp() {
        ModelClient model = mock(ModelClient.class);
        script = new ArrayDeque<>();
        when(model.step(any(), any(), any(), any(), anyInt(), any())).thenAnswer(i -> {
            ModelClient.StepResult next = script.poll();
            if (next == null) throw new AiUnavailableException("script is empty");
            return next;
        });
        AgentRunRepository runs = mock(AgentRunRepository.class);
        AgentStepRepository steps = mock(AgentStepRepository.class);
        when(runs.save(any())).thenAnswer(i -> i.getArgument(0));
        when(steps.save(any())).thenAnswer(i -> i.getArgument(0));
        runner = new AgentRunnerService(new AgentDefinitionService(JSON), List.of(), model, new AgentSchemaService(), runs, steps, JSON);
    }

    SplitJudgeAgentService service(String mode, String model, String effort) {
        return new SplitJudgeAgentService(runner, new AgentDefinitionService(JSON), new SplitAgentProperties(mode, model, effort, null, null, null, null, null, null, null));
    }

    static SplitMaterialDto material() {
        List<ChatTurnStateDto> turns = List.of(
                new ChatTurnStateDto(1, "user", START, "결제 금액 계산을 나눠서 고쳐 줘. 먼저 원인부터 확인해 줘.", null, null, null, null, null, null),
                new ChatTurnStateDto(2, "ai", START, "원인은 할인 적용 순서입니다.", "openai", "m", null, 10L, 10L, 10L));
        return new SplitMaterialDto("a1", true, START, turns, List.of(), Map.of("src/A.java", "class A {\n  int pay() { return 1; }\n}"), Map.of("src/A.java", "class A {}"),
                Map.of(), "요청 1개", "숨은 테스트 3/3 통과", List.of("무엇을 확인했나요?"), List.of("테스트를 돌려 봤습니다."));
    }

    static ModelClient.StepResult tool(String id, String name, String args) {
        return new ModelClient.StepResult("", List.of(new ModelClient.ToolCall(id, name, args)), 1000, 100, 0, "tool_use");
    }

    static Check check(String code, int points) {
        return new Check(code, "decomposition", RubricService.Track.DEV, RubricService.Method.JUDGE, points, "라벨 " + code, "판정 기준");
    }

    static CheckOutcome split(Check c) {
        List<JudgeView> views = List.of(
                new JudgeView("claude#1", "claude-haiku-5-5", true, 0, List.of("#T01"), "나눔"),
                new JudgeView("claude#2", "claude-haiku-5-5", false, 0, List.of(), "아님"),
                new JudgeView("openai#1", "gpt-6.1-terra", false, 0, List.of(), "아님"),
                new JudgeView("openai#2", "gpt-6.1-terra", false, 0, List.of(), "아님"));
        return new CheckOutcome(c.code(), c.label(), "JUDGE", c.points(), c.points() - 2, "SPLIT", List.of("#T01"), "판정 엇갈림", views);
    }

    static SplitCaseDto caseOf(Check c) {
        return SplitReviewService.toCase("a1", new SplitReviewService.Candidate(c, split(c), "# 과제"));
    }

    @Test
    @DisplayName("루프 도중 작업이 취소되면 실패 결과로 바꾸지 않고 취소 예외가 그대로 나간다")
    void cancelIsRethrownNotSwallowed() {
        script.add(tool("1", "no_such_tool", "{}"));
        script.add(tool("2", "submit_verdict", "{}"));
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        var job = new com.pair.domain.taskgen.service.JobCallService("job-1", null, JSON);
        job.canceledWhen(() -> checks.incrementAndGet() >= 2);
        SplitCaseDto c = caseOf(check("K1", 6));

        job.bind();
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service("agent", null, null).investigate(c, material()))
                    .isInstanceOf(com.pair.domain.taskgen.exception.JobCanceledException.class);
        } finally {
            com.pair.domain.taskgen.service.JobCallService.unbind();
        }

        assertThat(script).as("취소 뒤에는 다음 모델 호출을 보내지 않는다").hasSize(1);
    }

    @Test
    @DisplayName("입력에 체크의 판정 기준 설명(judgeHint)이 일반 판정과 같은 형태로 들어간다")
    void inputCarriesJudgeHint() {
        SplitCaseDto c = caseOf(check("K1", 6));
        assertThat(c.hint()).isNotBlank();
        assertThat(SplitJudgeAgentService.input(c, false)).contains("\n  판정 기준: " + c.hint());
    }

    @Test
    @DisplayName("도구를 쓰고 판정하면 기록에 글자 그대로 있는 인용만 남고 토큰과 도구 호출이 센다")
    void keepsOnlyQuotedEvidence() {
        script.add(tool("c1", "read_transcript", "{}"));
        script.add(tool("c2", "submit_verdict", "{\"shown\":true,\"reason\":\"원인부터 확인을 요청\",\"evidence\":["
                + "{\"source\":\"#T01\",\"quote\":\"먼저  원인부터 확인해 줘.\"},"
                + "{\"source\":\"#T01\",\"quote\":\"기록에 없는 문장입니다\"},"
                + "{\"source\":\"후속 Q1\",\"quote\":\"테스트를 돌려 봤습니다.\"},"
                + "{\"source\":\"#T09\",\"quote\":\"없는 턴의 문장\"}]}"));

        var r = service("shadow", null, null).investigate(caseOf(check("K1", 6)), material());

        assertThat(r.decided()).isTrue();
        assertThat(r.shown()).isTrue();
        assertThat(r.evidence()).containsExactly("#T01", "후속 Q1");
        assertThat(r.dropped()).isEqualTo(2);
        assertThat(r.steps()).isEqualTo(2);
        assertThat(r.toolCalls()).isEqualTo(2);
        assertThat(r.inputTokens()).isEqualTo(2000);
        assertThat(r.model()).isEqualTo("claude-sonnet-5-5");
        assertThat(r.effort()).isEqualTo("medium");
    }

    @Test
    @DisplayName("보임인데 확인된 인용이 하나도 없으면 판정 없음, 안 보임은 인용 없이도 정상")
    void shownNeedsVerifiedQuote() {
        script.add(tool("c1", "submit_verdict", "{\"shown\":true,\"reason\":\"봤다\",\"evidence\":[{\"source\":\"#T01\",\"quote\":\"지어낸 문장 지어낸 문장\"}]}"));
        var shownRun = service("shadow", null, null).investigate(caseOf(check("K1", 6)), material());
        assertThat(shownRun.decided()).isFalse();
        assertThat(shownRun.undecided()).contains("evidence");
        assertThat(shownRun.dropped()).isEqualTo(1);

        script.add(tool("c2", "submit_verdict", "{\"shown\":false,\"reason\":\"없다\",\"evidence\":[]}"));
        var notShown = service("shadow", null, null).investigate(caseOf(check("K1", 6)), material());
        assertThat(notShown.decided()).isTrue();
        assertThat(notShown.shown()).isFalse();
    }

    @Test
    @DisplayName("너무 짧은 인용은 근거로 치지 않는다")
    void shortQuoteDropped() {
        assertThat(SplitJudgeAgentService.quoted(material(), "#T01", "고쳐")).isFalse();
        assertThat(SplitJudgeAgentService.quoted(material(), "#T01", "원인부터 확인")).isTrue();
        assertThat(SplitJudgeAgentService.quoted(material(), "src/A.java", "int pay() { return 1; }")).isTrue();
        assertThat(SplitJudgeAgentService.quoted(material(), "코드 사실", "요청 1개")).isTrue();
        assertThat(SplitJudgeAgentService.quoted(material(), "알 수 없는 출처", "원인부터 확인")).isFalse();
    }

    @Test
    @DisplayName("예산(모델 호출 수)을 넘기면 decided=false 와 이유, 예외는 없다")
    void budgetExceeded() {
        for (int i = 0; i < 12; i++) script.add(tool("c" + i, "read_events", "{}"));
        var r = service("shadow", null, null).investigate(caseOf(check("K1", 6)), material());
        assertThat(r.decided()).isFalse();
        assertThat(r.undecided()).contains("budget");
        assertThat(r.steps()).isEqualTo(10);
    }

    @Test
    @DisplayName("모델 호출이 실패해도 예외 없이 decided=false")
    void modelFailure() {
        var r = service("shadow", null, null).investigate(caseOf(check("K1", 6)), material());
        assertThat(r.decided()).isFalse();
        assertThat(r.undecided()).contains("model call failed");
    }

    @Test
    @DisplayName("Haiku, luna 는 Sonnet 으로, high 같은 effort 는 medium 으로 낮춘다")
    void modelAndEffortGuard() {
        var p = new SplitAgentProperties("agent", "claude-haiku-5-5", "high", null, null, null, null, null, null, null);
        assertThat(p.modelOrDefault()).isEqualTo("claude-sonnet-5-5");
        assertThat(p.effortOrMedium()).isEqualTo("medium");
        assertThat(new SplitAgentProperties(null, "gpt-6-luna", "low", null, null, null, null, null, null, null).modelOrDefault()).isEqualTo("claude-sonnet-5-5");
        assertThat(new SplitAgentProperties(null, "gpt-6.1-terra", "low", null, null, null, null, null, null, null).modelOrDefault()).isEqualTo("gpt-6.1-terra");
        assertThat(new SplitAgentProperties(null, null, "low", null, null, null, null, null, null, null).effortOrMedium()).isEqualTo("low");
        assertThat(new SplitAgentProperties("bogus", null, null, null, null, null, null, null, null, null).modeOrOff(true)).isEqualTo("off");
        assertThat(new SplitAgentProperties(null, null, null, null, null, null, null, null, null, null).enabled(false)).isFalse();
        // 직군별 값이 있으면 그것, 없으면 mode
        var perTrack = new SplitAgentProperties("shadow", "agent", "", null, null, null, null, null, null, null, null, null, null, null);
        assertThat(perTrack.modeOrOff(true)).isEqualTo("agent");
        assertThat(perTrack.modeOrOff(false)).isEqualTo("shadow");
        assertThat(new SplitAgentProperties("off", null, "agent", null, null, null, null, null, null, null, null, null, null, null).enabled(true)).isFalse();
        assertThat(new SplitAgentProperties("off", null, "agent", null, null, null, null, null, null, null, null, null, null, null).enabled(false)).isTrue();
    }

    @Test
    @DisplayName("가중 투표 비율: OpenAI 표는 3배, 보임은 근거가 있는 표만")
    void weightedRatio() {
        SplitCaseDto c = caseOf(check("K1", 6));
        assertThat(c.votes()).extracting(SplitVoteDto::shown).containsExactly(true, false, false, false);
        assertThat(c.weightedRatio()).isEqualTo(1.0 / 8.0);
        assertThat(c.weightedShown()).isFalse();
    }

    @Test
    @DisplayName("agent 는 정한 결과로 바꾸고(가점은 전체 또는 0, 큰 감점은 전체 또는 0), 판정 없음이면 기존 결과를 쓴다")
    void adoptOnlyWhenDecided() {
        Check k1 = check("K1", 6);
        script.add(tool("c1", "submit_verdict", "{\"shown\":true,\"reason\":\"봄\",\"evidence\":[{\"source\":\"#T01\",\"quote\":\"원인부터 확인해 줘\"}]}"));
        SplitReviewService review = new SplitReviewService(service("agent", null, null), new SplitAgentProperties("agent", null, null, null, null, null, null, null, null, null));
        var out = review.review("a1", List.of(new SplitReviewService.Candidate(k1, split(k1), "# 과제")), material());
        CheckOutcome adopted = out.get("K1").outcome();
        assertThat(adopted.status()).isEqualTo("AWARDED");
        assertThat(adopted.deducted()).isZero();
        assertThat(adopted.evidence()).containsExactly("#T01");
        assertThat(adopted.judges()).hasSize(4);
        assertThat(out.get("K1").log()).containsEntry("adopted", true).containsEntry("weightedShown", false);

        Check s1 = check("S1", 5);
        script.add(tool("c2", "submit_verdict", "{\"shown\":false,\"reason\":\"해당 없음\",\"evidence\":[]}"));
        var penalty = review.review("a1", List.of(new SplitReviewService.Candidate(s1, split(s1), "# 과제")), material());
        assertThat(penalty.get("S1").outcome().status()).isEqualTo("PASSED");
        assertThat(penalty.get("S1").outcome().deducted()).isZero();

        // 스크립트가 비어 모델 호출이 실패 -> 기존 결과
        CheckOutcome base = split(k1);
        var failed = review.review("a1", List.of(new SplitReviewService.Candidate(k1, base, "# 과제")), material());
        assertThat(failed.get("K1").outcome()).isSameAs(base);
        assertThat(failed.get("K1").log()).containsEntry("adopted", false).containsEntry("decided", false);
    }

    @Test
    @DisplayName("shadow 는 에이전트를 돌려 기록만 하고 결과는 기존 그대로, off 는 아무것도 안 한다")
    void shadowAndOff() {
        Check k1 = check("K1", 6);
        CheckOutcome base = split(k1);
        script.add(tool("c1", "submit_verdict", "{\"shown\":false,\"reason\":\"없음\",\"evidence\":[]}"));
        SplitReviewService shadow = new SplitReviewService(service("shadow", null, null), new SplitAgentProperties("shadow", null, null, null, null, null, null, null, null, null));
        var out = shadow.review("a1", List.of(new SplitReviewService.Candidate(k1, base, "# 과제")), material());
        assertThat(out.get("K1").outcome()).isSameAs(base);
        assertThat(out.get("K1").log()).containsEntry("decided", true).containsEntry("shown", false).containsEntry("adopted", false);

        SplitReviewService off = new SplitReviewService(service("off", null, null), new SplitAgentProperties("off", null, null, null, null, null, null, null, null, null));
        assertThat(off.review("a1", List.of(new SplitReviewService.Candidate(k1, base, "# 과제")), material())).isEmpty();
        assertThat(script).isEmpty();
    }

    @Test
    @DisplayName("항상 에이전트 목록의 심판 체크는 표가 일치해도 넘기고, 목록 밖이거나 건너뜀이면 안 넘긴다. 기본은 갈린 체크만")
    void alwaysChecks() {
        var dev = new SplitAgentProperties("agent", null, null, "claude-sonnet-5-5", "medium", null, null, null, null, null, null, null, "A1", "F3, J1");
        SplitReviewService review = new SplitReviewService(service("agent", null, null), dev);
        CheckOutcome agreed = new CheckOutcome("J1", "라벨", "JUDGE", 6, 0, "AWARDED", List.of(), "일치", List.of());
        assertThat(review.isCandidate(agreed, false)).isTrue();
        assertThat(review.isCandidate(agreed, true)).isFalse();
        assertThat(review.isCandidate(new CheckOutcome("J1", "라벨", "JUDGE", 6, 6, "SKIPPED", List.of(), "", List.of()), false)).isFalse();
        assertThat(review.isCandidate(new CheckOutcome("J1", "라벨", "AUTO", 6, 0, "PASSED", List.of(), "", List.of()), false)).isFalse();
        assertThat(review.isCandidate(new CheckOutcome("K1", "라벨", "JUDGE", 6, 0, "AWARDED", List.of(), "", List.of()), false)).isFalse();
        assertThat(review.isCandidate(split(check("K1", 6)), false)).isTrue();
        assertThat(new SplitAgentProperties("agent", null, null, null, null, null, null, null, null, null).alwaysChecks(false)).isEmpty();
    }

    @Test
    @DisplayName("응시당 상한을 넘는 갈린 항목은 에이전트를 부르지 않고 기존 결과를 쓴다")
    void caseCap() {
        Check a = check("K1", 6);
        Check b = check("K2", 4);
        SplitAgentProperties p = new SplitAgentProperties("agent", null, null, null, null, null, null, null, 1, null);
        SplitReviewService review = new SplitReviewService(service("agent", null, null), p);
        script.add(tool("c1", "submit_verdict", "{\"shown\":false,\"reason\":\"없음\",\"evidence\":[]}"));
        CheckOutcome baseB = split(b);
        var out = review.review("a1", List.of(new SplitReviewService.Candidate(a, split(a), "# 과제"), new SplitReviewService.Candidate(b, baseB, "# 과제")), material());
        assertThat(out.get("K1").log()).containsEntry("adopted", true);
        assertThat(out.get("K2").outcome()).isSameAs(baseB);
        assertThat((String) out.get("K2").log().get("undecided")).contains("case cap");
    }

    @Test
    @DisplayName("상한을 넘으면 항상 보내는 체크가 먼저 조사되고, 기본 상한은 12")
    void alwaysChecksFirstUnderCap() {
        Check a = check("K2", 4);
        Check b = check("K1", 6);
        SplitAgentProperties p = new SplitAgentProperties("agent", null, null, "claude-sonnet-5-5", "medium", null, null, null, null, null, 1, null, "K1", null);
        SplitReviewService review = new SplitReviewService(service("agent", null, null), p);
        script.add(tool("c1", "submit_verdict", "{\"shown\":false,\"reason\":\"없음\",\"evidence\":[]}"));
        CheckOutcome baseA = split(a);
        var out = review.review("a1", List.of(new SplitReviewService.Candidate(a, baseA, "# 과제"), new SplitReviewService.Candidate(b, split(b), "# 과제")), material());
        assertThat(out.get("K1").log()).containsEntry("adopted", true);
        assertThat(out.get("K2").outcome()).isSameAs(baseA);
        assertThat(new SplitAgentProperties("agent", null, null, null, null, null, null, null, null, null).maxCasesPerAttemptOr()).isEqualTo(12);
    }
}
