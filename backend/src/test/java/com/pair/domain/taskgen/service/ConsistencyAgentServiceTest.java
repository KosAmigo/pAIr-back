package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.ReviewMaterialDto;
import com.pair.domain.agent.repository.AgentRunRepository;
import com.pair.domain.agent.repository.AgentStepRepository;
import com.pair.domain.agent.service.AgentDefinitionService;
import com.pair.domain.agent.service.AgentRunnerService;
import com.pair.domain.agent.service.AgentSchemaService;
import com.pair.domain.taskgen.dto.BlueprintDto;
import com.pair.global.config.TaskGenProperties;
import com.pair.global.config.TaskReviewProperties;
import com.pair.infra.ai.AiUnavailableException;
import com.pair.infra.ai.ModelClient;

/** 가짜 모델로 일관성 에이전트를 돈다: 도구 호출, 판정 후처리(인용 확인, 함정 근거 제외), 예산 초과와 모델 실패, review 단계 설정 따르기, 스위치 읽기 */
class ConsistencyAgentServiceTest {

    static final ObjectMapper JSON = new ObjectMapper();

    ModelClient model;
    Deque<ModelClient.StepResult> script;
    ConsistencyAgentService service;

    @BeforeEach
    void setUp() {
        model = mock(ModelClient.class);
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
        AgentRunnerService runner = new AgentRunnerService(new AgentDefinitionService(JSON), List.of(), model, new AgentSchemaService(), runs, steps, JSON);
        TaskGenProperties.Track biz = new TaskGenProperties.Track(null, null, null, null, null, new TaskGenProperties.Stage("claude-sonnet-5-5", "medium", 16000), null);
        TaskGenProperties.Track dev = new TaskGenProperties.Track(null, null, null, null, null, new TaskGenProperties.Stage("gpt-6.2-sol", "medium", 16000), null);
        TaskGenProperties props = new TaskGenProperties(null, null, null, null, null, null, null, null, null, null, null, null, new TaskGenProperties.Stages(dev, biz),
                null, null, null, null, null, null, 0);
        service = new ConsistencyAgentService(runner, new AgentDefinitionService(JSON), props, new TaskReviewProperties(new TaskReviewProperties.Consistency("agent", "shadow")));
    }

    static ReviewMaterialDto material() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("task/description.md", "강남 지점의 1월 매출 합계는 2,000원이다.\n이월 매출은 별도다.");
        files.put("data/sales.csv", "날짜,지점,매출\n2026-01-03,강남,1200\n2026-01-04,강남,900\n");
        return new ReviewMaterialDto(files);
    }

    static ModelClient.StepResult tool(String id, String name, String args) {
        return new ModelClient.StepResult("", List.of(new ModelClient.ToolCall(id, name, args)), 1000, 100, 0, "tool_use");
    }

    static String violation(String item, String path1, String quote1, String path2, String quote2) {
        return "{\"item\":\"" + item + "\",\"a\":{\"path\":\"" + path1 + "\",\"line\":1,\"quote\":\"" + quote1 + "\"},\"b\":{\"path\":\"" + path2 + "\",\"line\":2,\"quote\":\"" + quote2 + "\"},\"why\":\"값이 다릅니다\"}";
    }

    static BlueprintDto blueprint(String evidence) {
        return new BlueprintDto("t", "s", "c", "cat", List.of(), "강남 지점 매출", List.of(), List.of(), List.of(), List.of(new BlueprintDto.Flaw("누계 차이", "csv", evidence, "Q1")),
                List.of(), List.of(), null, List.of(), List.of(), List.of(), List.of());
    }

    @Test
    @DisplayName("도구를 쓰고 판정하면 두 곳이 글자 그대로 있는 지적만 남고, 토큰과 도구 호출이 센다")
    void keepsOnlyQuotedViolations() {
        script.add(tool("c1", "csv_query", "{\"path\":\"data/sales.csv\",\"aggregate\":\"sum\",\"column\":\"매출\"}"));
        script.add(tool("c2", "submit_verdict", "{\"violations\":["
                + violation("C2", "task/description.md", "강남 지점의 1월 매출 합계는 2,000원이다.", "data/sales.csv", "2026-01-03,강남,1200")
                + "," + violation("C2", "task/description.md", "없는 문장입니다", "data/sales.csv", "2026-01-04,강남,900")
                + "," + violation("C1", "task/description.md", "이월 매출은 별도다.", "task/description.md", "이월  매출은 별도다.") + "]}"));

        var r = service.run(false, blueprint("관계없는 근거 문장입니다"), material());

        assertThat(r.decided()).isTrue();
        assertThat(r.violations()).hasSize(1);
        var v = r.violations().getFirst();
        assertThat(v.item()).isEqualTo("C2");
        assertThat(v.quote()).isEqualTo("강남 지점의 1월 매출 합계는 2,000원이다." + ConsistencyAgentService.JOIN + "2026-01-03,강남,1200");
        assertThat(v.location()).isEqualTo("task/description.md:1" + ConsistencyAgentService.JOIN + "data/sales.csv:2");
        assertThat(r.dropped()).isEqualTo(2);
        assertThat(r.steps()).isEqualTo(2);
        assertThat(r.toolCalls()).isEqualTo(2);
        assertThat(r.inputTokens()).isEqualTo(2000);
        assertThat(r.model()).isEqualTo("claude-sonnet-5-5");
    }

    @Test
    @DisplayName("C2 지적의 한쪽이 함정 근거 문장과 겹치면 버린다")
    void dropsFlawEvidence() {
        script.add(tool("c1", "submit_verdict", "{\"violations\":[" + violation("C2", "task/description.md", "강남 지점의 1월 매출 합계는 2,000원이다.", "data/sales.csv", "2026-01-03,강남,1200") + "]}"));

        var r = service.run(false, blueprint("강남 지점의 1월 매출 합계는 2,000원이다."), material());

        assertThat(r.decided()).isTrue();
        assertThat(r.violations()).isEmpty();
        assertThat(r.dropped()).isEqualTo(1);
    }

    @Test
    @DisplayName("위반이 없다는 판정은 정상이다")
    void emptyVerdict() {
        script.add(tool("c1", "submit_verdict", "{\"violations\":[]}"));
        var r = service.run(false, null, material());
        assertThat(r.decided()).isTrue();
        assertThat(r.violations()).isEmpty();
    }

    @Test
    @DisplayName("판정 없이 도구만 쓰다 모델 호출 예산을 넘으면 decided=false 와 이유, 예외는 없다")
    void budgetExceeded() {
        for (int i = 0; i < 12; i++) script.add(tool("c" + i, "list_files", "{}"));
        var r = service.run(false, null, material());
        assertThat(r.decided()).isFalse();
        assertThat(r.reason()).contains("budget");
        assertThat(r.violations()).isEmpty();
        assertThat(r.steps()).isEqualTo(10);
    }

    @Test
    @DisplayName("모델 호출이 실패해도 예외 없이 decided=false")
    void modelFailure() {
        var r = service.run(false, null, material());
        assertThat(r.decided()).isFalse();
        assertThat(r.reason()).contains("model call failed");
    }

    @Test
    @DisplayName("모델과 추론 강도는 직군의 품질 게이트 review 단계 설정을 따른다(개발은 다른 회사 모델)")
    void followsReviewStage() {
        script.add(tool("c1", "submit_verdict", "{\"violations\":[]}"));
        var r = service.run(true, null, material());
        assertThat(r.model()).isEqualTo("gpt-6.2-sol");
        assertThat(r.effort()).isEqualTo("medium");
        verify(model).step(eq("gpt-6.2-sol"), any(), any(), any(), eq(16000), eq("medium"));
    }

    @Test
    @DisplayName("에이전트 모델을 따로 지정하면 그 모델을 쓰고, 비어 있으면 review 단계 모델")
    void agentModelOverride() {
        var props = new TaskReviewProperties(null, new TaskReviewProperties.AgentModel(" claude-sonnet-5-5 ", " "));
        assertThat(props.agentModelOr(true, "gpt-6.2-sol")).isEqualTo("claude-sonnet-5-5");
        assertThat(props.agentModelOr(false, "claude-sonnet-5-5-biz")).isEqualTo("claude-sonnet-5-5-biz");
        assertThat(new TaskReviewProperties(null).agentModelOr(true, "gpt-6.2-sol")).isEqualTo("gpt-6.2-sol");
    }

    @Test
    @DisplayName("첫 글에는 파일 목록과 의도한 결함이 있고 본문은 없다")
    void inputHasListNotBodies() {
        String input = ConsistencyAgentService.input(blueprint("근거 문장입니다 근거"), material());
        assertThat(input).contains("data/sales.csv (").contains("task/description.md (").contains("[의도한 결함").contains("근거 문장입니다 근거");
        assertThat(input).doesNotContain("2026-01-03,강남,1200");
    }

    @Test
    @DisplayName("스위치는 직군별: 비었거나 모르는 값은 classic, shadow 와 agent 는 그대로, 한 직군을 바꿔도 다른 직군은 그대로")
    void switchValuesPerTrack() {
        assertThat(new TaskReviewProperties(null).consistencyMode(true)).isEqualTo("classic");
        assertThat(new TaskReviewProperties(new TaskReviewProperties.Consistency(null, null)).consistencyMode(false)).isEqualTo("classic");
        var mixed = new TaskReviewProperties(new TaskReviewProperties.Consistency(" Agent ", "nope"));
        assertThat(mixed.consistencyMode(true)).isEqualTo("agent");
        assertThat(mixed.consistencyMode(false)).isEqualTo("classic");
        var other = new TaskReviewProperties(new TaskReviewProperties.Consistency("classic", "shadow"));
        assertThat(other.consistencyMode(true)).isEqualTo("classic");
        assertThat(other.consistencyMode(false)).isEqualTo("shadow");
        assertThat(service.mode(true)).isEqualTo("agent");
        assertThat(service.mode(false)).isEqualTo("shadow");
    }

    @Test
    @DisplayName("application.yml 기본값: 개발은 shadow, 비개발은 classic, 에이전트 모델은 개발만 Sonnet, 비개발은 비워 review 모델을 따른다")
    void shippedDefaults() {
        var yaml = new org.springframework.beans.factory.config.YamlPropertiesFactoryBean();
        yaml.setResources(new org.springframework.core.io.ClassPathResource("application.yml"));
        var source = new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(yaml.getObject());
        var resolver = new org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver(
                List.of(new org.springframework.core.env.PropertiesPropertySource("yml", yaml.getObject())));
        TaskReviewProperties props = new org.springframework.boot.context.properties.bind.Binder(List.of(source), resolver)
                .bind("pair.taskgen.review", TaskReviewProperties.class).get();
        assertThat(props.consistencyMode(true)).isEqualTo("shadow");
        assertThat(props.consistencyMode(false)).isEqualTo("classic");
        assertThat(props.agentModelOr(true, "review-dev")).isEqualTo("claude-sonnet-5-5");
        assertThat(props.agentModelOr(false, "review-biz")).isEqualTo("review-biz");
    }
}
