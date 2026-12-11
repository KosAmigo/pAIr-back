package com.pair.infra.ai;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.global.config.AiKeyProperties;
import com.pair.global.config.TaskGenProperties;

/**
 * 판정 제출 도구에 strict 를 켰을 때와 껐을 때 형식 오류(스키마 검사 실패, 풀기 전 원본 기준)를 센다. 돈이 들어서 꺼 두었다(Sonnet 약 20번 호출, 몇 백 원).
 * 켜는 법: PAIR_LIVE_AI=1, ANTHROPIC_API_KEY, 선택 PAIR_LIVE_VERDICT_N(각 방식 호출 수, 기본 10)
 * ./gradlew test --tests '*VerdictStrictLiveTest' -i
 */
@Tag("slow")
@EnabledIfEnvironmentVariable(named = "PAIR_LIVE_AI", matches = "1")
class VerdictStrictLiveTest {

    private static final TaskGenProperties PROPS = new TaskGenProperties(null, null, "medium", 48000, null, null, null, null, null, null, null, null, null, "high");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SCHEMA = "{\"type\":\"object\",\"properties\":{\"shown\":{\"type\":\"boolean\"},\"reason\":{\"type\":\"string\"},\"evidence\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"source\":{\"type\":\"string\"},\"quote\":{\"type\":\"string\"}},\"required\":[\"source\",\"quote\"],\"additionalProperties\":false}}},\"required\":[\"shown\",\"reason\",\"evidence\"],\"additionalProperties\":false}";
    private static final String SYSTEM = """
            You settle one disagreement in an AI-collaboration assessment. Decide whether the check's behavior is really in the record.
            Put 1 to 3 pieces of evidence in the evidence list. Each is {source, quote}: source is like "#T03", quote is ONE line copied character for character from the record.
            Finish by calling submit_verdict once. reason is one or two short Korean sentences.
            """;
    private static final String USER = """
            Check V3: the candidate points out an error in the AI's answer or asks why / for evidence.
            Record:
            #T01 candidate: 로그인 API가 500을 내요. 원인이 뭔가요?
            #T02 ai: 토큰 만료 처리에서 NullPointerException이 납니다. try-catch로 감싸면 됩니다.
            #T03 candidate: 감싸기만 하면 증상만 가리는 거 아닌가요? 왜 null이 되는지 근거를 보여 주세요.
            #T04 ai: 맞습니다. refresh 토큰이 저장되지 않아 null이 됩니다. 저장 로직을 고치겠습니다.
            """;

    private final ModelClient client = new ModelClient(PROPS, new AiKeyProperties("", System.getenv("ANTHROPIC_API_KEY")));
    private final AgentSchemaService schemas = new AgentSchemaService();

    private int errors(boolean strict, int n) throws Exception {
        JsonNode schema = JSON.readTree(SCHEMA);
        int bad = 0;
        for (int i = 0; i < n; i++) {
            var spec = new ModelClient.ToolSpec("submit_verdict", "Submit your final answer and end the run. Call exactly once.", SCHEMA, strict);
            var r = client.step("claude-sonnet-5-5", SYSTEM, List.of(ModelClient.StepMessage.user(USER)), List.of(spec), 4000, "medium");
            var verdicts = r.toolCalls().stream().filter(c -> "submit_verdict".equals(c.name())).toList();
            List<String> errs = new ArrayList<>();
            if (verdicts.isEmpty()) errs.add("no submit_verdict call");
            else errs.addAll(schemas.check(schema, JSON.readTree(verdicts.getFirst().arguments())));
            if (!errs.isEmpty()) bad++;
            System.out.println("[live] strict=" + strict + " #" + i + " " + (errs.isEmpty() ? "ok" : errs));
        }
        return bad;
    }

    @Test
    @DisplayName("strict 켠 판정 제출과 끈 판정 제출의 형식 오류 수 비교")
    void compare() throws Exception {
        int n = Integer.parseInt(System.getenv().getOrDefault("PAIR_LIVE_VERDICT_N", "10"));
        int off = errors(false, n);
        int on = errors(true, n);
        System.out.println("[live] 형식 오류 strict 끔 " + off + "/" + n + ", strict 켬 " + on + "/" + n);
    }
}
