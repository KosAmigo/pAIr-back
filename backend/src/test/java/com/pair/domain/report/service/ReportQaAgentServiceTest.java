package com.pair.domain.report.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.domain.report.dto.ReportQaMaterialDto;
import com.pair.domain.report.dto.ReportQaResponse;
import com.pair.global.config.ReportQaProperties;
import com.pair.infra.ai.AiUnavailableException;
import com.pair.infra.ai.ModelClient;

/** 가짜 모델로 근거 질문 에이전트를 돈다: 인용 검증(지어낸 인용 거절과 재시도), 근거 없음, 설정 */
class ReportQaAgentServiceTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final ReportQaMaterialDto MATERIAL = new ReportQaMaterialDto(
            "총점 62 / 100\n[항목 usage] AI 활용력 14/20\n- U1 첫 질문에서 무엇을 하려는지(목표)를 밝히지 않음 | 상태 AWARDED | 사유: 첫 질문에 목표가 드러남 | 근거 #T01",
            "과제 T-1: 우편번호 정리\n[채점 기준표]\nU1 첫 질문에서 무엇을 하려는지(목표)를 밝히지 않음 (배점 4)");

    Deque<ModelClient.StepResult> script;
    ReportQaAgentService service;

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
        AgentDefinitionService defs = new AgentDefinitionService(JSON);
        AgentRunnerService runner = new AgentRunnerService(defs, List.of(), model, new AgentSchemaService(), runs, steps, JSON);
        service = new ReportQaAgentService(runner, defs, new ReportQaProperties("on", null, null, null, null, null, null, null));
    }

    static ModelClient.StepResult call(String id, String name, String args) {
        return new ModelClient.StepResult("", List.of(new ModelClient.ToolCall(id, name, args)), 1000, 100, 0, "tool_use");
    }

    static ModelClient.StepResult verdict(String id, String found, String answer, String citations) {
        return call(id, "submit_verdict", "{\"found\":" + found + ",\"answer\":\"" + answer + "\",\"citations\":" + citations + "}");
    }

    @Test
    @DisplayName("원문에 있는 인용으로 답하면 ANSWERED")
    void answeredWithVerifiedCitation() {
        script.add(call("1", "read_scores", "{}"));
        script.add(verdict("2", "true", "총점은 62점입니다.", "[{\"source\":\"scores\",\"quote\":\"총점 62 / 100\"}]"));

        ReportQaResponse r = service.ask(MATERIAL, "총점이 몇 점이야?");

        assertThat(r.status()).isEqualTo(ReportQaResponse.ANSWERED);
        assertThat(r.citations()).hasSize(1);
        assertThat(r.toolCalls()).isEqualTo(2);
    }

    @Test
    @DisplayName("지어낸 인용은 거절되고, 고쳐 다시 내면 통과한다")
    void fakeQuoteIsRefusedThenFixed() {
        script.add(call("1", "read_scores", "{}"));
        script.add(verdict("2", "true", "총점은 80점입니다.", "[{\"source\":\"scores\",\"quote\":\"총점 80 / 100\"}]"));
        script.add(verdict("3", "true", "총점은 62점입니다.", "[{\"source\":\"scores\",\"quote\":\"총점 62 / 100\"}]"));

        ReportQaResponse r = service.ask(MATERIAL, "총점이 몇 점이야?");

        assertThat(r.status()).isEqualTo(ReportQaResponse.ANSWERED);
        assertThat(r.citations().getFirst().quote()).isEqualTo("총점 62 / 100");
    }

    @Test
    @DisplayName("계속 지어낸 인용만 내면 FAILED 이고 인용이 응답에 나가지 않는다")
    void persistentFakeQuoteFails() {
        script.add(verdict("1", "true", "총점은 80점입니다.", "[{\"source\":\"scores\",\"quote\":\"총점 80 / 100\"}]"));
        script.add(verdict("2", "true", "총점은 80점입니다.", "[{\"source\":\"scores\",\"quote\":\"총점 80 / 100\"}]"));

        ReportQaResponse r = service.ask(MATERIAL, "총점이 몇 점이야?");

        assertThat(r.status()).isEqualTo(ReportQaResponse.FAILED);
        assertThat(r.citations()).isEmpty();
    }

    @Test
    @DisplayName("근거가 없다고 하면 NO_EVIDENCE, 접두어가 없으면 고치게 한다")
    void noEvidence() {
        script.add(verdict("1", "false", "응시자가 쓴 코드는 알 수 없습니다.", "[]"));
        script.add(verdict("2", "false", "근거 없음: 리포트에 코드 내용이 없습니다.", "[]"));

        ReportQaResponse r = service.ask(MATERIAL, "응시자가 쓴 코드의 버그는?");

        assertThat(r.status()).isEqualTo(ReportQaResponse.NO_EVIDENCE);
        assertThat(r.answer()).startsWith("근거 없음");
        assertThat(r.citations()).isEmpty();
    }

    @Test
    @DisplayName("답 안의 「 」 문구도 원문에 있어야 한다")
    void bracketQuoteChecked() {
        assertThat(ReportQaAgentService.refusal(MATERIAL, json("{\"found\":true,\"answer\":\"「없는 문장입니다」 라고 합니다.\",\"citations\":[{\"source\":\"scores\",\"quote\":\"총점 62 / 100\"}]}"))).contains("not found");
        assertThat(ReportQaAgentService.refusal(MATERIAL, json("{\"found\":true,\"answer\":\"「총점 62 / 100」 입니다.\",\"citations\":[{\"source\":\"scores\",\"quote\":\"총점 62 / 100\"}]}"))).isNull();
    }

    @Test
    @DisplayName("짧은 인용과 알 수 없는 출처는 근거로 치지 않는다")
    void shortOrUnknownSource() {
        assertThat(ReportQaAgentService.quoted(MATERIAL, "scores", "총점")).isFalse();
        assertThat(ReportQaAgentService.quoted(MATERIAL, "chat", "총점 62 / 100")).isFalse();
        assertThat(ReportQaAgentService.quoted(MATERIAL, "task", "우편번호 정리")).isTrue();
    }

    @Test
    @DisplayName("모델 설정이 비었거나 claude 가 아니면 Sonnet 이고 effort 는 low, medium 만")
    void propertiesNeverLeaveClaude() {
        assertThat(new ReportQaProperties("on", "", "high", null, null, null, null, null).modelOrDefault()).isEqualTo("claude-sonnet-5-5");
        assertThat(new ReportQaProperties("on", "gpt-6-sol", "high", null, null, null, null, null).modelOrDefault()).isEqualTo("claude-sonnet-5-5");
        assertThat(new ReportQaProperties("on", "claude-haiku-5-5", "medium", null, null, null, null, null).modelOrDefault()).isEqualTo("claude-haiku-5-5");
        assertThat(new ReportQaProperties("on", null, "high", null, null, null, null, null).effortOrLow()).isEqualTo("low");
        assertThat(new ReportQaProperties(null, null, null, null, null, null, null, null).enabled()).isFalse();
        assertThat(new ReportQaProperties("ON", null, null, null, null, null, null, null).enabled()).isTrue();
    }

    static com.fasterxml.jackson.databind.JsonNode json(String s) {
        try {
            return JSON.readTree(s);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
