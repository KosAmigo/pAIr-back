package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.service.AgentDefinitionService;

/** 에이전트 정의(resources/agent/*.md)의 판정 스키마가 조용히 일반 도구로 빠지지 않는지 본다 */
class AgentVerdictSchemaStrictTest {

    @Test
    @DisplayName("모든 에이전트의 판정 스키마는 엄격 모드로 나간다(minimum 같은 제약은 받는 쪽 검사로 옮겨짐)")
    void everyVerdictSchemaIsSentAsStrict() {
        var definitions = new AgentDefinitionService(new ObjectMapper());

        assertThat(definitions.names()).isNotEmpty();
        for (String name : definitions.names()) {
            var def = definitions.get(name);
            var spec = new ModelClient.ToolSpec("submit_verdict", "d", def.verdictSchema().toString(), true);

            var sent = ModelClient.strictMarked(List.of(spec)).getFirst();

            assertThat(sent.inputSchema()).as(name + " 의 판정 스키마가 엄격 모드 조건을 못 맞춤").contains(AnthropicEffortInterceptor.STRICT_MARK);
        }
    }

    @Test
    @DisplayName("엄격 모드로 보내려고 뗀 minimum 은 정의에 그대로 남아 받는 쪽 검사가 계속 쓴다")
    void definitionKeepsItsBounds() {
        var def = new AgentDefinitionService(new ObjectMapper()).get("review-consistency");

        assertThat(def.verdictSchema().toString()).contains("\"minimum\"");
    }
}
