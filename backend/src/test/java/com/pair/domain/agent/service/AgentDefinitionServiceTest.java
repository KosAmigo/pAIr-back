package com.pair.domain.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.exception.AgentDefinitionException;

/** 에이전트 정의 파일(resources/agent/*.md) 읽기: 머리말·예산 기본값·시스템 글, 틀린 파일은 어디가 틀렸는지 알려 준다(스프링 없음) */
class AgentDefinitionServiceTest {

    private final AgentDefinitionService service = new AgentDefinitionService(new ObjectMapper());

    private static final String OK = """
            ---
            name: demo
            model: gpt-6.1-terra
            tools: [read_transcript, calc]
            budget: {maxSteps: 4}
            verdictSchema:
              type: object
              properties:
                ok: {type: boolean}
              required: [ok]
              additionalProperties: false
            ---
            You judge things.
            Second line.
            """;

    @Test
    @DisplayName("머리말과 시스템 글을 읽고, 안 적은 예산 항목과 출력 한도는 기본값을 쓴다")
    void parsesFrontMatter() {
        var d = service.parse("demo", OK);

        assertThat(d.name()).isEqualTo("demo");
        assertThat(d.model()).isEqualTo("gpt-6.1-terra");
        assertThat(d.effort()).isNull();
        assertThat(d.tools()).containsExactly("read_transcript", "calc");
        assertThat(d.budget().maxSteps()).isEqualTo(4);
        assertThat(d.budget().maxToolCalls()).isEqualTo(30);
        assertThat(d.maxOutputTokens()).isEqualTo(4000);
        assertThat(d.verdictSchema().path("required").get(0).asText()).isEqualTo("ok");
        assertThat(d.systemPrompt()).isEqualTo("You judge things.\nSecond line.");
    }

    @Test
    @DisplayName("name 을 안 적으면 파일 이름을 쓴다")
    void nameDefaultsToFileName() {
        assertThat(service.parse("from-file", OK.replace("name: demo\n", "")).name()).isEqualTo("from-file");
    }

    @Test
    @DisplayName("틀린 정의는 파일 이름과 이유를 알려 준다: 머리말 없음, model 없음, tools 모양, submit_verdict 직접 적기, 스키마 모양, 글 없음")
    void rejectsBadDefinitions() {
        assertThatThrownBy(() -> service.parse("bad", "그냥 글")).isInstanceOf(AgentDefinitionException.class).hasMessageContaining("bad.md");
        assertThatThrownBy(() -> service.parse("bad", OK.replace("model: gpt-6.1-terra\n", ""))).hasMessageContaining("model");
        assertThatThrownBy(() -> service.parse("bad", OK.replace("tools: [read_transcript, calc]", "tools: calc"))).hasMessageContaining("tools");
        assertThatThrownBy(() -> service.parse("bad", OK.replace("[read_transcript, calc]", "[calc, submit_verdict]"))).hasMessageContaining("submit_verdict");
        assertThatThrownBy(() -> service.parse("bad", OK.replace("type: object\n  properties", "type: array\n  properties"))).hasMessageContaining("verdictSchema");
        assertThatThrownBy(() -> service.parse("bad", OK.substring(0, OK.indexOf("You judge")))).hasMessageContaining("시스템 글");
    }

    @Test
    @DisplayName("배포된 정의(attempt-reader-test)를 읽을 수 있고, 모르는 이름은 있는 이름을 알려 준다. 정의가 쓰는 도구는 모두 실제 도구다")
    void loadsShippedDefinitions() {
        var d = service.get("attempt-reader-test");
        assertThat(d.tools()).isNotEmpty();
        assertThat(d.model()).startsWith("claude-");
        assertThat(d.verdictSchema().path("additionalProperties").asBoolean(true)).isFalse();

        var known = new ArrayList<String>();
        new AttemptToolService(null, null, new ObjectMapper(), null).tools().forEach(t -> known.add(t.name()));
        new TaskToolService(null, null, null, null, null, null, null).tools().forEach(t -> known.add(t.name()));
        new CalcToolService(null).tools().forEach(t -> known.add(t.name()));
        assertThat(known).containsAll(d.tools());

        assertThatThrownBy(() -> service.get("없는-에이전트")).isInstanceOf(AgentDefinitionException.class).hasMessageContaining("attempt-reader-test");
    }
}
