package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentDefinitionDto;
import com.pair.domain.agent.dto.AgentResultDto;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.scoring.dto.AgentShadowDto;
import com.pair.domain.scoring.service.RubricService.Check;
import com.pair.domain.scoring.service.ScoringService.CheckOutcome;
import com.pair.global.config.AgentProperties;
import com.pair.global.config.PairProperties;

/** 채점 에이전트(그림자): 판정 읽기, 근거 확인, 실패 처리, 기존 판정과 비교. 모델은 가짜(AgentRunnerService 를 가짜로) */
class GradeAgentServiceTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final List<Check> CHECKS = RubricService.checksFor(true).stream().filter(c -> List.of("C1", "C2", "J3", "P3").contains(c.code())).toList();
    /** 턴 1~3, 이벤트 0~5, 파일 두 개, 후속 질문 2개가 있는 응시 */
    static final GradeAgentService.EvidenceContext CTX = GradeAgentService.context(List.of(1, 2, 3), 6, Set.of("src/Order.java", "NOTES.md"), 2);

    AgentRunnerService runner;
    PairProperties pair = new PairProperties(null, null, null, null, null, null, Map.of("claude-sonnet-5-5", new PairProperties.Price(2.0, 10.0)));

    @BeforeEach
    void setUp() {
        runner = mock(AgentRunnerService.class);
    }

    GradeAgentService service(AgentProperties props) {
        return new GradeAgentService(runner, new AgentDefinitionService(JSON), props, pair, JSON);
    }

    AgentResultDto decided(String verdictJson) throws Exception {
        return new AgentResultDto(7L, true, JSON.readTree(verdictJson), null, 4, 6, 20000, 1500, 5000, 12000);
    }

    // ── 근거 확인 ─────────────────

    @Test
    @DisplayName("근거는 실제 있는 턴, 이벤트, 후속 질문, 파일을 가리킬 때만 인정한다")
    void evidenceResolves() {
        assertThat(GradeAgentService.resolves("#T03", CTX)).isTrue();
        assertThat(GradeAgentService.resolves("T01 첫 질문", CTX)).isTrue();
        assertThat(GradeAgentService.resolves("event 5 save src/Order.java", CTX)).isTrue();
        assertThat(GradeAgentService.resolves("[2] run", CTX)).isTrue();
        assertThat(GradeAgentService.resolves("Q2", CTX)).isTrue();
        assertThat(GradeAgentService.resolves("NOTES.md", CTX)).isTrue();
        assertThat(GradeAgentService.resolves("src/Order.java 42행", CTX)).isTrue();
        // 없는 것
        assertThat(GradeAgentService.resolves("#T09", CTX)).isFalse();
        assertThat(GradeAgentService.resolves("event 6", CTX)).isFalse(); // 이벤트는 0~5
        assertThat(GradeAgentService.resolves("Q3", CTX)).isFalse();
        assertThat(GradeAgentService.resolves("src/Missing.java", CTX)).isFalse();
        assertThat(GradeAgentService.resolves("그냥 이유를 적음", CTX)).isFalse();
        assertThat(GradeAgentService.resolves("", CTX)).isFalse();
        // 있는 것과 없는 것을 함께 대면 인정하지 않는다
        assertThat(GradeAgentService.resolves("#T01, #T09", CTX)).isFalse();
    }

    // ── 판정 읽기 ─────────────────

    @Test
    @DisplayName("에이전트 판정을 읽어 근거를 확인하고, 없는 근거만 댄 판정은 NO_EVIDENCE, 판정이 빠진 항목은 MISSING 으로 둔다")
    void parsesVerdictsAndChecksEvidence() throws Exception {
        when(runner.run(any(AgentDefinitionDto.class), anyString())).thenReturn(decided("""
                {"verdicts":[
                  {"code":"C1","violated":true,"evidence":["#T01","event 99"],"reason":"확인 없이 넣음"},
                  {"code":"C2","violated":true,"evidence":["#T77"],"reason":"틀린 수치"},
                  {"code":"J3","violated":false,"evidence":["event 2"],"reason":"문제 없음"}
                ]}"""));

        AgentShadowDto s = service(AgentProperties.off()).run("77", "# 과제", "규칙", CHECKS, CTX, null);

        assertThat(s.decided()).isTrue();
        assertThat(s.runId()).isEqualTo(7L);
        assertThat(s.steps()).isEqualTo(4);
        assertThat(s.toolCalls()).isEqualTo(6);
        var byCode = s.checks().stream().collect(java.util.stream.Collectors.toMap(AgentShadowDto.CheckView::code, v -> v));
        assertThat(byCode.get("C1").status()).isEqualTo("DEDUCTED");
        assertThat(byCode.get("C1").deducted()).isEqualTo(5);
        assertThat(byCode.get("C1").evidence()).containsExactly("#T01");
        assertThat(byCode.get("C1").droppedEvidence()).containsExactly("event 99");
        assertThat(byCode.get("C2").status()).isEqualTo("NO_EVIDENCE");
        assertThat(byCode.get("C2").deducted()).isZero();
        assertThat(byCode.get("J3").status()).isEqualTo("PASSED");
        assertThat(byCode.get("P3").status()).isEqualTo("MISSING");
        // 비용: 입력 20000 × $2/1M + 출력 1500 × $10/1M
        assertThat(s.costUsd()).isEqualTo(0.055);
    }

    @Test
    @DisplayName("에이전트 입력: 응시 ID·판정할 항목·과제 글이 들어가고, 판정 스키마의 code 는 이번 항목들로 좁혀진다")
    void buildsInputAndSchema() throws Exception {
        when(runner.run(any(AgentDefinitionDto.class), anyString())).thenReturn(decided("{\"verdicts\":[]}"));

        service(AgentProperties.off()).run("sample:att-1", "# 과제\n본문", "채점 규칙 글", CHECKS, CTX, null);

        var def = ArgumentCaptor.forClass(AgentDefinitionDto.class);
        var input = ArgumentCaptor.forClass(String.class);
        verify(runner).run(def.capture(), input.capture());
        assertThat(input.getValue()).contains("attemptId: sample:att-1").contains("C1, C2, J3, P3").contains("# 과제\n본문");
        assertThat(def.getValue().name()).isEqualTo("grade-judge");
        assertThat(def.getValue().systemPrompt()).contains("채점 규칙 글").contains("investigator");
        var codes = def.getValue().verdictSchema().path("properties").path("verdicts").path("items").path("properties").path("code").path("enum");
        assertThat(codes).extracting(JsonNode::asText).containsExactly("C1", "C2", "J3", "P3");
        assertThat(def.getValue().tools()).contains("read_transcript", "list_events", "diff_files").doesNotContain("get_answer_key");
    }

    @Test
    @DisplayName("모델은 실험 옵션 > 설정(pair.agent) > 정의 파일 순으로 정한다")
    void modelPriority() throws Exception {
        when(runner.run(any(AgentDefinitionDto.class), anyString())).thenReturn(decided("{\"verdicts\":[]}"));
        var cfg = AgentProperties.ofShadow(new AgentProperties.GradeShadow(true, "claude-haiku-5-5", "low", null));

        assertThat(service(AgentProperties.off()).run("1", "p", "s", CHECKS, CTX, null).model()).isEqualTo("claude-sonnet-5-5"); // 정의 파일
        var withCfg = service(cfg).run("1", "p", "s", CHECKS, CTX, null);
        assertThat(withCfg.model()).isEqualTo("claude-haiku-5-5");
        assertThat(withCfg.effort()).isEqualTo("low");
        assertThat(service(cfg).run("1", "p", "s", CHECKS, CTX, "claude-opus-5-5").model()).isEqualTo("claude-opus-5-5");
    }

    // ── 실패 ─────────────────

    @Test
    @DisplayName("에이전트가 판정하지 못하면(예산 초과 등) 판정 없는 결과를 돌려준다")
    void undecidedHasNoChecks() {
        when(runner.run(any(AgentDefinitionDto.class), anyString())).thenReturn(
                new AgentResultDto(8L, false, null, "step budget exceeded (14 model calls)", 14, 20, 90000, 3000, 0, 60000));

        AgentShadowDto s = service(AgentProperties.off()).run("1", "p", "s", CHECKS, CTX, null);

        assertThat(s.decided()).isFalse();
        assertThat(s.reason()).contains("budget");
        assertThat(s.checks()).isEmpty();
        assertThat(s.costUsd()).isGreaterThan(0); // 못 끝내도 쓴 비용은 남긴다
    }

    @Test
    @DisplayName("에이전트 실행이 예외를 던져도 밖으로 던지지 않는다")
    void exceptionIsContained() {
        when(runner.run(any(AgentDefinitionDto.class), anyString())).thenThrow(new IllegalStateException("모델 키 없음"));

        AgentShadowDto s = service(AgentProperties.off()).run("1", "p", "s", CHECKS, CTX, null);

        assertThat(s.decided()).isFalse();
        assertThat(s.reason()).contains("IllegalStateException").contains("모델 키 없음");
        assertThat(s.checks()).isEmpty();
    }

    // ── 기존 판정과 비교 ─────────────────

    @Test
    @DisplayName("기존 판정(합친 결과)과 감점 여부가 같은지 항목마다 채운다")
    void comparesWithJudges() throws Exception {
        when(runner.run(any(AgentDefinitionDto.class), anyString())).thenReturn(decided("""
                {"verdicts":[
                  {"code":"C1","violated":true,"evidence":["#T01"],"reason":"a"},
                  {"code":"C2","violated":false,"evidence":[],"reason":"b"},
                  {"code":"J3","violated":true,"evidence":["event 1"],"reason":"c"},
                  {"code":"P3","violated":false,"evidence":[],"reason":"d"}
                ]}"""));
        GradeAgentService svc = service(AgentProperties.off());
        AgentShadowDto raw = svc.run("1", "p", "s", CHECKS, CTX, null);

        Map<String, CheckOutcome> judged = Map.of(
                "C1", new CheckOutcome("C1", "l", "JUDGE", 5, 5, "DEDUCTED", List.of("#T01"), "r"),
                "C2", new CheckOutcome("C2", "l", "JUDGE", 5, 0, "PASSED", List.of(), "r"),
                "J3", new CheckOutcome("J3", "l", "JUDGE", 3, 0, "SPLIT", List.of(), "r"),   // 판정 엇갈림이지만 감점 0
                "P3", new CheckOutcome("P3", "l", "JUDGE", 3, 3, "DEDUCTED", List.of("#T02"), "r"));
        AgentShadowDto cmp = svc.compare(raw, judged);

        var byCode = cmp.checks().stream().collect(java.util.stream.Collectors.toMap(AgentShadowDto.CheckView::code, v -> v));
        assertThat(byCode.get("C1").agree()).isTrue();
        assertThat(byCode.get("C2").agree()).isTrue();
        assertThat(byCode.get("J3").agree()).isFalse();
        assertThat(byCode.get("J3").judgeStatus()).isEqualTo("SPLIT");
        assertThat(byCode.get("P3").agree()).isFalse();
        assertThat(byCode.get("P3").judgeDeducted()).isEqualTo(3);
    }
}
