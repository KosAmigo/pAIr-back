package com.pair.domain.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentBudgetDto;
import com.pair.domain.agent.dto.AgentDefinitionDto;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.global.config.AiKeyProperties;
import com.pair.global.config.TaskGenProperties;
import com.pair.infra.ai.ModelClient;

/**
 * 실제 모델이 도구를 골라 부르고 submit_verdict 로 끝내는지 확인한다(저장소는 가짜, 도구는 고정 데이터). 돈이 들어서 꺼 두었다(몇 원).
 * 켜는 법: 환경 변수 PAIR_LIVE_AI=1, ANTHROPIC_API_KEY, OPENAI_API_KEY 를 두고 ./gradlew test --tests '*AgentRunnerLiveTest'
 * (모델은 PAIR_LIVE_CLAUDE, PAIR_LIVE_GPT 로 바꾼다). DB 에 있는 실제 응시로 돌리려면 서버를 띄우고 AgentRunnerService.run("attempt-reader-test", "attemptId=...") 를 부른다.
 */
@Tag("slow")
@EnabledIfEnvironmentVariable(named = "PAIR_LIVE_AI", matches = "1")
class AgentRunnerLiveTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TaskGenProperties PROPS = new TaskGenProperties(null, null, "medium", 48000, null, null, null, null, null, null, null, null, null, null, null, "high");

    private final AgentToolService fixtures = () -> List.of(
            new AgentToolDto("read_transcript", "Read the chat between the candidate and the AI assistant as numbered turns.",
                    "{\"type\":\"object\",\"properties\":{\"attemptId\":{\"type\":\"string\"}},\"required\":[\"attemptId\"],\"additionalProperties\":false}",
                    a -> "#T01 user: 락 순서가 왜 문제인지 알려 줘\n#T02 ai: 두 스레드가 락을 반대 순서로 잡아서 교착이 납니다.\n#T03 user: 고쳐 줘"),
            new AgentToolDto("list_events", "List the candidate's work events with index.",
                    "{\"type\":\"object\",\"properties\":{\"attemptId\":{\"type\":\"string\"},\"types\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},\"required\":[\"attemptId\"],\"additionalProperties\":false}",
                    a -> "[1] 2026-11-30T09:05:00Z save path=src/A.java\n[3] 2026-11-30T09:10:00Z save path=src/A.java"));

    private void run(String model, String effort) {
        var def = new AgentDefinitionDto("live-test", model, effort, 2000, List.of("read_transcript", "list_events"), new AgentBudgetDto(8, 12, 60_000, 90),
                AgentRunnerServiceTest.schema("{\"type\":\"object\",\"properties\":{\"turnCount\":{\"type\":\"integer\"},\"saveCount\":{\"type\":\"integer\"},\"candidateAskedAbout\":{\"type\":\"string\"},\"evidence\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},\"required\":[\"turnCount\",\"saveCount\",\"candidateAskedAbout\",\"evidence\"],\"additionalProperties\":false}"),
                "You check one candidate's work record. Read the chat with read_transcript and the events with list_events (types: save), count the chat turns and the save events, say in one Korean sentence what the candidate asked first, and give evidence like T01 or event 1. Then call submit_verdict.");
        var runs = mock(AgentRunRepository.class);
        var steps = mock(AgentStepRepository.class);
        when(runs.save(any())).thenAnswer(i -> i.getArgument(0));
        var client = new ModelClient(PROPS, new AiKeyProperties(System.getenv("OPENAI_API_KEY"), System.getenv("ANTHROPIC_API_KEY")));
        var runner = new AgentRunnerService(null, List.of(fixtures), client, new AgentSchemaService(), runs, steps, JSON);

        var r = runner.run(def, "attemptId=7");

        System.out.println("[live-agent] " + model + " decided=" + r.decided() + " steps=" + r.steps() + " tools=" + r.toolCalls() + " tokens=" + r.inputTokens() + "/" + r.outputTokens()
                + " ms=" + r.millis() + " verdict=" + r.verdict() + " reason=" + r.reason());
        assertThat(r.decided()).as(String.valueOf(r.reason())).isTrue();
        assertThat(r.verdict().get("turnCount").asInt()).isEqualTo(3);
        assertThat(r.verdict().get("saveCount").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("Claude 가 도구로 응시 기록을 읽고 판정한다")
    void claude() {
        run(System.getenv().getOrDefault("PAIR_LIVE_CLAUDE", "claude-haiku-5-5"), System.getenv().getOrDefault("PAIR_LIVE_EFFORT", "low"));
    }

    @Test
    @DisplayName("GPT 가 도구로 응시 기록을 읽고 판정한다(도구와 추론 강도는 함께 못 써서 강도는 none 으로 간다)")
    void gpt() {
        run(System.getenv().getOrDefault("PAIR_LIVE_GPT", "gpt-6-luna"), "none");
    }
}
