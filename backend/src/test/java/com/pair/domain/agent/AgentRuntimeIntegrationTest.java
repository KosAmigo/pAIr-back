package com.pair.domain.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.entity.AgentRun;
import com.pair.domain.agent.entity.AgentStep;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.domain.agent.service.AgentToolService;
import com.pair.domain.attempt.dto.AttemptStateDto;
import com.pair.domain.attempt.dto.ChatTurnStateDto;
import com.pair.domain.attempt.entity.Attempt;
import com.pair.domain.attempt.repository.AttemptStateRepository;
import com.pair.domain.attempt.service.AttemptRegistryService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.ExamIntegrationTest;
import com.pair.infra.ai.ModelClient;

/**
 * 실제 저장소(H2)와 스프링 연결로 에이전트 런타임을 확인한다: 도구 묶음이 모두 등록되고, 배포된 에이전트 정의는 있는 도구만 쓰며,
 * 가짜 모델이 도구로 응시 기록을 읽어 판정하면 agent_runs / agent_steps 에 저장된다. 모델 호출은 가짜(실제 호출 없음).
 */
class AgentRuntimeIntegrationTest extends ExamIntegrationTest {

    @Autowired AgentDefinitionService definitions;
    @Autowired List<AgentToolService> toolServices;
    @Autowired AgentRunRepository runs;
    @Autowired AgentStepRepository steps;
    @Autowired AgentSchemaService schemas;
    @Autowired AttemptStateRepository store;
    @Autowired AttemptRegistryService registry;
    @Autowired TaskRepository taskRecords;
    @Autowired TaskFileRepository taskFiles;
    @Autowired TaskQuestionRepository taskQuestions;
    @Autowired ObjectMapper json;

    String attemptId;

    @BeforeEach
    void setUp() {
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        Instant start = Instant.now();
        Attempt r = registry.save(Attempt.self(1L, 1L, "gpt-test", start));
        attemptId = String.valueOf(r.getId());
        store.create(new AttemptStateDto(attemptId, TestTasks.SELF_DEV, "openai", "gpt-test", start, null, null, null,
                AttemptStateDto.Status.SOLVING, List.of(), null, null), Map.of("src/A.java", "class A {}"));
        store.appendTurn(attemptId, new ChatTurnStateDto(1, "user", start, "락 순서가 왜 문제야?", null, null, null, null, null, null));
        store.appendTurn(attemptId, new ChatTurnStateDto(2, "ai", start.plusSeconds(3), "반대 순서로 잡아서요.", "openai", "gpt-test", null, 5L, 6L, 100L));
        store.appendEvent(attemptId, "save", Map.of("path", "src/A.java", "length", 14, "content", "class A { }\n"));
        store.appendEvent(attemptId, "run", Map.of("passed", true));
    }

    @Test
    @DisplayName("도구는 모두 등록되고 이름이 안 겹치며, 배포된 에이전트 정의는 있는 도구만 적는다")
    void shippedDefinitionsUseKnownTools() {
        List<String> known = toolServices.stream().flatMap(s -> s.tools().stream()).map(AgentToolDto::name).toList();
        assertThat(known).doesNotHaveDuplicates().contains("read_transcript", "list_events", "read_event", "read_final_file", "diff_files",
                "list_task_files", "read_task_file", "get_answer_key", "query_csv", "calc");
        assertThat(definitions.names()).contains("attempt-reader-test");
        for (String name : definitions.names()) {
            assertThat(known).as(name + " 의 허용 도구").containsAll(definitions.get(name).tools());
        }
    }

    @Test
    @DisplayName("가짜 모델이 도구 두 개를 함께 불러 응시 기록을 읽고 판정하면, 판정과 단계가 DB 에 저장된다")
    void runsAgainstRealRepositories() {
        ModelClient model = mock(ModelClient.class);
        when(model.step(any(), any(), any(), any(), anyInt(), any())).thenReturn(
                new ModelClient.StepResult("", List.of(
                        new ModelClient.ToolCall("c1", "read_transcript", "{\"attemptId\":\"" + attemptId + "\"}"),
                        new ModelClient.ToolCall("c2", "list_events", "{\"attemptId\":\"" + attemptId + "\",\"types\":[\"save\"]}")), 100, 20, 0, "tool_use"),
                new ModelClient.StepResult("", List.of(new ModelClient.ToolCall("c3", "submit_verdict",
                        "{\"turnCount\":2,\"saveCount\":1,\"candidateAskedAbout\":\"락 순서\",\"evidence\":[\"T01\",\"event 1\"]}")), 150, 30, 0, "tool_use"));
        var runner = new AgentRunnerService(definitions, toolServices, model, schemas, runs, steps, json);

        var result = runner.run("attempt-reader-test", "attemptId=" + attemptId);

        assertThat(result.decided()).isTrue();
        assertThat(result.verdict().get("turnCount").asInt()).isEqualTo(2);
        assertThat(result.steps()).isEqualTo(2);
        AgentRun saved = runs.findById(result.runId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(AgentRun.Status.DECIDED);
        assertThat(saved.getAgentName()).isEqualTo("attempt-reader-test");
        assertThat(saved.getInputTokens()).isEqualTo(250);
        assertThat(saved.getVerdict()).contains("락 순서");
        var rows = steps.findByRunIdOrderByIdAsc(result.runId());
        assertThat(rows).extracting(AgentStep::getToolName).containsExactly("read_transcript", "list_events", "submit_verdict");
        assertThat(rows.get(0).getOutputSummary()).contains("#T01 user").contains("락 순서가 왜 문제야?");
        assertThat(rows.get(0).isError()).isFalse();
        assertThat(rows.get(1).getOutputSummary()).contains("save path=src/A.java");
        assertThat(rows.get(0).getInputTokens()).isEqualTo(100);
        assertThat(rows.get(1).getInputTokens()).isZero(); // 한 모델 호출의 토큰은 첫 행에만
    }
}
