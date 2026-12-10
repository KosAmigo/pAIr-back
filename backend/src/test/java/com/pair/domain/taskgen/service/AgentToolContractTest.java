package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentBudgetDto;
import com.pair.domain.agent.dto.AgentDefinitionDto;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.dto.ReviewMaterialDto;
import com.pair.domain.agent.exception.AgentToolException;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.domain.agent.service.AgentToolService;
import com.pair.domain.agent.service.AttemptToolService;
import com.pair.domain.agent.service.CalcToolService;
import com.pair.domain.agent.service.ReviewToolService;
import com.pair.domain.agent.service.TaskToolService;
import com.pair.domain.scoring.dto.SplitMaterialDto;
import com.pair.domain.scoring.service.SplitToolService;
import com.pair.domain.task.dto.AiLimitsDto;
import com.pair.infra.ai.ModelClient;

/** 모델에게 주는 모든 도구 묶음(등록된 것과 실행 때 넘기는 것)이 같은 계약을 지키는지 한 번에 본다 */
class AgentToolContractTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final JsonNode VERDICT_SCHEMA = parse("{\"type\":\"object\",\"properties\":{\"ok\":{\"type\":\"boolean\"}},\"required\":[\"ok\"],\"additionalProperties\":false}");

    static JsonNode parse(String s) {
        try {
            return JSON.readTree(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static Map<String, List<AgentToolDto>> bundles() {
        Map<String, List<AgentToolDto>> out = new LinkedHashMap<>();
        out.put("Attempt", new AttemptToolService(null, null, JSON, null).tools());
        out.put("Task", new TaskToolService(null, null, null, null, null, null, null).tools());
        out.put("Calc", new CalcToolService(null).tools());
        out.put("TaskFix", new TaskFixToolService(new com.pair.domain.taskgen.dto.TaskFixTaskDto("t", "BIZ", List.of(new com.pair.domain.taskgen.dto.TaskFixDocDto("docs/a.md", "", null, List.of("본문"))), Map.of(), List.of(), List.of()),
                List.of(), new TaskFixCheckService(List.of()), (i, t) -> new TaskFixRewriteService.Rewritten(t, 0), 1, 0.1).tools());
        out.put("Review",ReviewToolService.tools(new ReviewMaterialDto(Map.of("task/description.md", "본문"))));
        out.put("Split", SplitToolService.tools(new SplitMaterialDto("a1", true, Instant.now(), List.of(), List.of(), Map.of(), Map.of(), Map.of(), "", "", List.of(), List.of())));
        out.put("SplitBiz", SplitToolService.tools(new SplitMaterialDto("a1", false, Instant.now(), List.of(), List.of(), Map.of(), Map.of(), Map.of("자료/a.csv", "x,y\n1,2\n"), "", "", List.of(), List.of())));
        out.put("Solo", new SoloAgentService.Tools(List.of(), new AiLimitsDto(5, 2, 1000), null, Map.of("src/Main.java", "class Main {}")).list(true));
        return out;
    }

    @Test
    @DisplayName("모든 묶음의 도구: 설명이 있고, 입력 스키마가 type object + additionalProperties false 인 JSON 이며, 묶음 안에서 이름이 겹치지 않는다")
    void everyToolHasDescriptionAndStrictSchema() {
        for (var e : bundles().entrySet()) {
            assertThat(e.getValue()).as(e.getKey()).isNotEmpty();
            assertThat(e.getValue()).as(e.getKey()).extracting(AgentToolDto::name).doesNotHaveDuplicates();
            for (AgentToolDto t : e.getValue()) {
                String at = e.getKey() + "/" + t.name();
                assertThat(t.description()).as(at).isNotBlank();
                assertThat(t.handler()).as(at).isNotNull();
                JsonNode s = parse(t.inputSchema());
                assertThat(s.path("type").asText()).as(at).isEqualTo("object");
                assertThat(s.path("additionalProperties").isBoolean() && !s.path("additionalProperties").asBoolean()).as(at).isTrue();
                for (JsonNode r : s.path("required")) assertThat(s.path("properties").has(r.asText())).as(at + " required " + r.asText()).isTrue();
            }
        }
    }

    @Test
    @DisplayName("판정 갈림: 개발은 기록 도구만, 비개발은 search_text, csv_query, calc 를 더 받고 묶음 이름이 정의와 맞는다")
    void splitToolsetsMatchDefinition() {
        var biz = bundles().get("SplitBiz");
        var dev = bundles().get("Split");
        assertThat(biz).extracting(AgentToolDto::name).contains("read_material", "search_text", "csv_query", "calc");
        assertThat(dev).extracting(AgentToolDto::name).doesNotContain("search_text", "csv_query", "calc");
        var def = new com.pair.domain.agent.service.AgentDefinitionService(JSON).get("judge-split");
        var material = new SplitMaterialDto("a1", false, Instant.now(), List.of(), List.of(), Map.of(), Map.of(), Map.of(), "", "", List.of(), List.of());
        assertThat(def.toolsets()).containsAll(SplitToolService.toolsets(material));
        assertThat(new com.pair.domain.agent.service.AgentDefinitionService(JSON).get("review-consistency").toolsets()).containsAll(ReviewToolService.TOOLSETS);
        assertThat(new com.pair.domain.agent.service.AgentDefinitionService(JSON).get("solo-solver-dev").toolsets()).containsExactly("practice");
        assertThat(new com.pair.domain.agent.service.AgentDefinitionService(JSON).get("solo-solver-biz").toolsets()).containsExactly("practice");
    }

    @Test
    @DisplayName("일관성 검수: 시스템 글이 search_text, csv_query 먼저, read_file 범위 지정, calc 순서를 말하고 예산이 12단계 40호출이다")
    void consistencyDefinitionHasSearchFirstProcedure() {
        var def = new com.pair.domain.agent.service.AgentDefinitionService(JSON).get("review-consistency");
        assertThat(def.systemPrompt()).contains("search_text", "csv_query", "fromLine and toLine", "calc");
        assertThat(def.budget().maxSteps()).isEqualTo(12);
        assertThat(def.budget().maxToolCalls()).isEqualTo(40);
    }

    @Test
    @DisplayName("과제 수정 에이전트: 정의의 toolsets 가 실행이 넘기는 묶음을 모두 허용하고, 판정 도구 이름이 submit_fix 다")
    void taskFixDefinitionMatchesToolsets() {
        var def = new com.pair.domain.agent.service.AgentDefinitionService(JSON).get("task-fix");
        assertThat(def.toolsets()).containsAll(TaskFixToolService.TOOLSETS);
        assertThat(def.model()).isEqualTo("claude-sonnet-5-5");
        assertThat(def.verdictSchema().path("properties").path("verdict").path("enum")).hasSize(2);
        assertThat(def.systemPrompt()).contains("submit_fix");
    }

    @Test
    @DisplayName("판정 검문: 검문이 거절한 판정은 받지 않고 거절 글을 모델에게 돌려주며, 다음에 통과하면 끝난다")
    void verdictGateRefusesThenAccepts() {
        ModelClient model = mock(ModelClient.class);
        List<List<ModelClient.StepMessage>> seen = new ArrayList<>();
        java.util.ArrayDeque<ModelClient.StepResult> script = new java.util.ArrayDeque<>();
        script.add(new ModelClient.StepResult("", List.of(new ModelClient.ToolCall("c1", "submit_fix", "{\"ok\":true}")), 1, 1, 0, "tool_use"));
        script.add(new ModelClient.StepResult("", List.of(new ModelClient.ToolCall("c2", "submit_fix", "{\"ok\":false}")), 1, 1, 0, "tool_use"));
        when(model.step(any(), any(), any(), any(), anyInt(), any())).thenAnswer(i -> {
            seen.add(new ArrayList<>(i.<List<ModelClient.StepMessage>>getArgument(2)));
            return script.poll();
        });
        AgentRunRepository runs = mock(AgentRunRepository.class);
        AgentStepRepository steps = mock(AgentStepRepository.class);
        when(runs.save(any())).thenAnswer(i -> i.getArgument(0));
        when(steps.save(any())).thenAnswer(i -> i.getArgument(0));
        AgentRunnerService runner = new AgentRunnerService(null, List.of(), model, new AgentSchemaService(), runs, steps, JSON);
        AgentDefinitionDto def = new AgentDefinitionDto("contract", "claude-haiku-5-5", "low", 1000, List.of(), new AgentBudgetDto(5, 5, 1_000_000, 60), VERDICT_SCHEMA, "x");
        var opts = new AgentRunnerService.RunOptions(List.of(), "submit_fix", null, null, null).withVerdictGate(v -> v.path("ok").asBoolean() ? "run_checks still fails" : null);
        var result = runner.run(def, "go", opts);
        assertThat(result.decided()).isTrue();
        assertThat(result.verdict().path("ok").asBoolean()).isFalse();
        assertThat(seen.get(1).getLast().toolResults().getFirst().content()).startsWith("Not accepted: run_checks still fails");
    }

    @Test
    @DisplayName("스프링에 등록되는 도구 서비스들은 서로 이름이 겹치지 않는다")
    void registeredToolNamesAreUnique() {
        List<AgentToolService> registered = List.of(new AttemptToolService(null, null, JSON, null), new TaskToolService(null, null, null, null, null, null, null), new CalcToolService(null));
        List<String> names = new ArrayList<>();
        registered.forEach(s -> s.tools().forEach(t -> names.add(t.name())));
        assertThat(names).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("필수 값이 빠진 입력은 예외 대신 모델에게 돌려줄 글(AgentToolException 이나 문자열)로 끝난다")
    void missingRequiredArgumentsGiveModelFacingText() {
        for (var e : bundles().entrySet()) {
            for (AgentToolDto t : e.getValue()) {
                if (parse(t.inputSchema()).path("required").isEmpty()) continue;
                try {
                    assertThat(t.handler().apply(JSON.createObjectNode())).as(e.getKey() + "/" + t.name()).isNotNull();
                } catch (AgentToolException ex) {
                    assertThat(ex.getMessage()).as(e.getKey() + "/" + t.name()).isNotBlank();
                }
            }
        }
    }

    @Test
    @DisplayName("러너는 모르는 속성, 틀린 형식의 입력을 도구에 넘기지 않고 오류 글로 돌려준다")
    void runnerReturnsErrorTextForBadInput() {
        for (var e : bundles().entrySet()) {
            for (AgentToolDto t : e.getValue()) {
                String result = bad(t, "{\"zzz\":1}");
                assertThat(result).as(e.getKey() + "/" + t.name()).startsWith("Invalid arguments").contains("unknown property 'zzz'");
            }
        }
    }

    /** 이 도구 하나를 실행 때 넘겨, 모델이 잘못된 입력으로 부른 뒤 받은 도구 결과 글을 돌려준다 */
    private static String bad(AgentToolDto tool, String args) {
        ModelClient model = mock(ModelClient.class);
        List<List<ModelClient.StepMessage>> seen = new ArrayList<>();
        java.util.ArrayDeque<ModelClient.StepResult> script = new java.util.ArrayDeque<>();
        script.add(new ModelClient.StepResult("", List.of(new ModelClient.ToolCall("c1", tool.name(), args)), 1, 1, 0, "tool_use"));
        script.add(new ModelClient.StepResult("", List.of(new ModelClient.ToolCall("c2", "submit_verdict", "{\"ok\":true}")), 1, 1, 0, "tool_use"));
        when(model.step(any(), any(), any(), any(), anyInt(), any())).thenAnswer(i -> {
            seen.add(new ArrayList<>(i.<List<ModelClient.StepMessage>>getArgument(2)));
            return script.poll();
        });
        AgentRunRepository runs = mock(AgentRunRepository.class);
        AgentStepRepository steps = mock(AgentStepRepository.class);
        when(runs.save(any())).thenAnswer(i -> i.getArgument(0));
        when(steps.save(any())).thenAnswer(i -> i.getArgument(0));
        AgentRunnerService runner = new AgentRunnerService(null, List.of(), model, new AgentSchemaService(), runs, steps, JSON);
        AgentDefinitionDto def = new AgentDefinitionDto("contract", "claude-haiku-5-5", "low", 1000, List.of(), new AgentBudgetDto(5, 5, 1_000_000, 60), VERDICT_SCHEMA, "x");
        assertThat(runner.run(def, "go", new AgentRunnerService.RunOptions(List.of(tool), null, null, null, null)).decided()).isTrue();
        return seen.get(1).getLast().toolResults().getFirst().content();
    }
}
