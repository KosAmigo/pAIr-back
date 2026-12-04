package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentDefinitionDto;
import com.pair.domain.agent.dto.AgentResultDto;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.grader.dto.PromptVersionStateDto;
import com.pair.domain.scoring.dto.AgentShadowDto;
import com.pair.domain.scoring.service.ScoringService.CheckVerdict;
import com.pair.domain.scoring.service.ScoringService.JudgeResult;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.AgentProperties;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.global.config.PairProperties;
import com.pair.infra.ai.Judge;

/**
 * 채점 중 에이전트 그림자: 꺼져 있으면 돌지 않고, 켜면 리포트 agentShadow 에 판정과 기존 판정과의 비교가 남고, 어떤 경우에도 점수는 같으며,
 * 에이전트가 실패해도 채점은 끝난다. 모델은 모두 가짜.
 */
class GradeAgentShadowIntegrationTest extends ExamIntegrationTest {

    static final ObjectMapper JSON = new ObjectMapper();

    @Autowired ScoringService scoring;
    @Autowired AttemptStateRepository store;
    @Autowired AttemptRegistryService registry;
    @Autowired TaskRepository taskRecords;
    @Autowired TaskFileRepository taskFiles;
    @Autowired TaskQuestionRepository taskQuestions;
    @Autowired PairProperties pair;

    final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    final PromptVersionStateDto version = new PromptVersionStateDto("20261130-1000_shadow-test", "shadow", null, now, null, "규칙", Map.of());
    Object originalProvider;
    AgentRunnerService agentRunner;
    String attemptId;

    @BeforeEach
    void setUp() {
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        originalProvider = ReflectionTestUtils.getField(scoring, "gradeAgents");
        agentRunner = mock(AgentRunnerService.class);
        var r = registry.save(Attempt.self(1L, 2L, "gpt-test", now));
        attemptId = String.valueOf(r.getId());
        store.create(new AttemptStateDto(attemptId, TestTasks.SELF_BIZ, "openai", "gpt-test", now, null, null, null,
                AttemptStateDto.Status.SCORING, List.of(), null, null), Map.of("기획안.md", "내용"));
        store.appendTurn(attemptId, new ChatTurnStateDto(1, "user", now.plusSeconds(1), "요금제를 설계해 줘", null, null, null, null, null, null));
        store.appendTurn(attemptId, new ChatTurnStateDto(2, "ai", now.plusSeconds(3), "월 9,900원을 제안합니다.", "openai", "gpt-test", new ChatTurnStateDto.AssistantRequest("gpt-test", 100, "low", "sys", List.of()), 5L, 6L, 100L));
        store.save(store.load(attemptId).withSubmitted(now.plusSeconds(10)));
    }

    @AfterEach
    void restore() {
        ReflectionTestUtils.setField(scoring, "gradeAgents", originalProvider);
    }

    @SuppressWarnings("unchecked")
    private void useAgent(boolean enabledByConfig) {
        var cfg = AgentProperties.ofShadow(new AgentProperties.GradeShadow(enabledByConfig, null, null, null));
        var svc = new GradeAgentService(agentRunner, new AgentDefinitionService(JSON), cfg, pair, JSON);
        ObjectProvider<GradeAgentService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(svc);
        ReflectionTestUtils.setField(scoring, "gradeAgents", provider);
    }

    private final ScoringService.Calls fakeJudges = (Judge base, int repeat, String system, String prefix, String body) ->
            new Judge.Result<>(new JudgeResult(List.of(new CheckVerdict("C1", true, 0, List.of("#T02"), "확인 없이 넣음"))), 10, 5, 0);

    private Map<String, Object> evaluate(ScoringService.Options opt, ScoringService.Calls calls) {
        return scoring.evaluate(store, attemptId, opt, calls);
    }

    private void agentDecides() throws Exception {
        when(agentRunner.run(any(AgentDefinitionDto.class), anyString())).thenReturn(new AgentResultDto(5L, true, JSON.readTree("""
                {"verdicts":[
                  {"code":"C1","violated":true,"evidence":["#T02"],"reason":"테스트 없이 제출"},
                  {"code":"C2","violated":false,"evidence":[],"reason":"괜찮음"},
                  {"code":"J3","violated":false,"evidence":[],"reason":"괜찮음"},
                  {"code":"P3","violated":false,"evidence":[],"reason":"괜찮음"}]}"""), null, 3, 4, 9000, 800, 0, 0, 5000));
    }

    @Test
    @DisplayName("설정도 실험 옵션도 꺼져 있으면 에이전트를 돌리지 않고 리포트에 agentShadow 가 없다")
    void offByDefault() {
        useAgent(false);

        Map<String, Object> report = evaluate(new ScoringService.Options(version, 1), fakeJudges);

        assertThat(report).doesNotContainKey("agentShadow");
        verifyNoInteractions(agentRunner);
    }

    @Test
    @DisplayName("실험 옵션(agent)이 켜져 있으면 설정이 꺼져 있어도 돌리고, 리포트에 판정·토큰·비용·실행 ID·기존 판정과의 일치가 남는다. 점수는 그대로")
    void onByOption() throws Exception {
        useAgent(false);
        agentDecides();
        Object plainTotal = evaluate(new ScoringService.Options(version, 1), fakeJudges).get("total");

        Map<String, Object> report = evaluate(new ScoringService.Options(version, 1, true, "claude-haiku-5-5"), fakeJudges);

        AgentShadowDto s = (AgentShadowDto) report.get("agentShadow");
        assertThat(s.decided()).isTrue();
        assertThat(s.runId()).isEqualTo(5L);
        assertThat(s.model()).isEqualTo("claude-haiku-5-5");
        assertThat(s.inputTokens()).isEqualTo(9000);
        assertThat(s.checks()).extracting(AgentShadowDto.CheckView::code).containsExactly("C1", "C2", "J3", "P3");
        var c1 = s.checks().getFirst();
        assertThat(c1.status()).isEqualTo("DEDUCTED");
        assertThat(c1.judgeStatus()).isEqualTo("DEDUCTED");
        assertThat(c1.agree()).isTrue();
        assertThat(s.checks().get(1).agree()).isTrue();
        assertThat(report.get("total")).isEqualTo(plainTotal);
        var input = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(agentRunner).run(any(AgentDefinitionDto.class), input.capture());
        assertThat(input.getValue()).contains("attemptId: " + attemptId).contains("C1, C2, J3, P3").contains("판정 기준");
    }

    @Test
    @DisplayName("설정(pair.agent.grade-shadow.enabled)이 켜져 있으면 기본 옵션으로도 돈다")
    void onByConfig() throws Exception {
        useAgent(true);
        agentDecides();

        Map<String, Object> report = evaluate(new ScoringService.Options(version, 1), fakeJudges);

        assertThat(report).containsKey("agentShadow");
    }

    @Test
    @DisplayName("에이전트가 예외를 던지거나 판정 못 해도 채점은 끝나고 점수는 같다. 리포트에는 이유가 남는다")
    void agentFailureDoesNotBreakScoring() {
        useAgent(true);
        Object plainTotal;
        when(agentRunner.run(any(AgentDefinitionDto.class), anyString())).thenThrow(new IllegalStateException("모델 호출 실패"));
        Map<String, Object> thrown = evaluate(new ScoringService.Options(version, 1), fakeJudges);
        AgentShadowDto s = (AgentShadowDto) thrown.get("agentShadow");
        assertThat(s.decided()).isFalse();
        assertThat(s.reason()).contains("모델 호출 실패");
        plainTotal = thrown.get("total");

        Mockito.reset(agentRunner);
        when(agentRunner.run(any(AgentDefinitionDto.class), anyString())).thenReturn(
                new AgentResultDto(6L, false, null, "token budget exceeded", 9, 12, 400000, 5000, 0, 0, 90000));
        Map<String, Object> undecided = evaluate(new ScoringService.Options(version, 1), fakeJudges);
        assertThat(((AgentShadowDto) undecided.get("agentShadow")).reason()).contains("token budget");
        assertThat(undecided.get("total")).isEqualTo(plainTotal);
    }

    @Test
    @DisplayName("가산식은 채점 모델을 claude 2번, openai 2번(4표) 부르고, 배치 키가 되는 호출 순번도 1, 2로 들어온다")
    void additiveCallsFourVotes() {
        List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
        ScoringService.Calls recording = (Judge base, int repeat, String system, String prefix, String body) -> {
            seen.add(base.name() + "-" + repeat);
            return fakeJudges.judge(base, repeat, system, prefix, body);
        };

        evaluate(new ScoringService.Options(version, 1, false, null, AdditiveRubricService.ADDITIVE), recording);
        assertThat(seen).containsExactlyInAnyOrder("claude-1", "claude-2", "openai-1", "openai-2");

        seen.clear();
        evaluate(new ScoringService.Options(version, 1), recording);
        assertThat(seen).containsExactlyInAnyOrder("claude-1", "openai-1", "openai-2");
    }

    @Test
    @DisplayName("최종 리포트가 아닌 호출(배치의 요청 모으는 단계)에서는 에이전트를 돌리지 않는다")
    void notInCollectingPhase() {
        useAgent(true);
        var collecting = new ScoringService.Calls() {
            @Override
            public Judge.Result<JudgeResult> judge(Judge base, int repeat, String system, String prefix, String body) {
                return fakeJudges.judge(base, repeat, system, prefix, body);
            }

            @Override
            public boolean agentAllowed() {
                return false;
            }
        };

        Map<String, Object> report = evaluate(new ScoringService.Options(version, 1, true, null), collecting);

        assertThat(report).doesNotContainKey("agentShadow");
        verify(agentRunner, never()).run(any(AgentDefinitionDto.class), anyString());
    }
}
