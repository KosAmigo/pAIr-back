package com.pair.domain.agent.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.agent.dto.AgentBudgetDto;
import com.pair.domain.agent.dto.AgentDefinitionDto;
import com.pair.domain.agent.exception.AgentDefinitionException;

/**
 * 에이전트 정의를 resources/agent/*.md 에서 읽는다. 에이전트를 하나 늘리는 일은 파일 하나를 더하는 일이다.
 * 파일 모양: 첫 줄 ---, 머리말(YAML), ---, 그 아래가 시스템 글.
 * <pre>
 * ---
 * name: grade-judge          # 없으면 파일 이름
 * model: claude-haiku-5-5     # 모델 이름(회사는 이름으로 고른다)
 * effort: low                 # 선택. 추론 강도 (OpenAI 모델은 도구와 같이 못 써서 무시된다)
 * maxOutputTokens: 4000       # 선택. 모델 호출 한 번의 출력 한도
 * tools: [read_transcript]    # 허용 도구 이름. 여기 없는 도구는 모델에게 보이지 않는다
 * budget: {maxSteps: 12, maxToolCalls: 30, maxTokens: 200000, maxSeconds: 180}   # 선택
 * verdictSchema: {type: object, ...}   # submit_verdict 입력 스키마(JSON Schema, 엄격)
 * ---
 * 시스템 글...
 * </pre>
 */
@Service
public class AgentDefinitionService {

    private final ObjectMapper json;
    private volatile Map<String, AgentDefinitionDto> all;

    public AgentDefinitionService(ObjectMapper json) {
        this.json = json;
    }

    public AgentDefinitionDto get(String name) {
        AgentDefinitionDto d = all().get(name);
        if (d == null) throw new AgentDefinitionException("없는 에이전트 정의입니다: " + name + " (있는 것: " + String.join(", ", all().keySet()) + ")");
        return d;
    }

    public List<String> names() {
        return new ArrayList<>(all().keySet());
    }

    private Map<String, AgentDefinitionDto> all() {
        if (all == null) {
            synchronized (this) {
                if (all == null) all = load();
            }
        }
        return all;
    }

    private Map<String, AgentDefinitionDto> load() {
        Map<String, AgentDefinitionDto> out = new TreeMap<>();
        try {
            for (Resource r : new PathMatchingResourcePatternResolver().getResources("classpath*:agent/*.md")) {
                String file = r.getFilename() == null ? "" : r.getFilename().replaceFirst("\\.md$", "");
                AgentDefinitionDto d = parse(file, new String(r.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
                if (out.put(d.name(), d) != null) throw new AgentDefinitionException("에이전트 이름이 겹칩니다: " + d.name());
            }
        } catch (IOException e) {
            throw new AgentDefinitionException("에이전트 정의를 읽지 못했습니다: " + e.getMessage());
        }
        return out;
    }

    /** 파일 하나를 정의로 바꾼다. 형식이 틀리면 어느 파일의 무엇이 틀렸는지 알려 준다 */
    AgentDefinitionDto parse(String file, String text) {
        String t = text.replace("\r\n", "\n");
        if (!t.startsWith("---\n")) throw new AgentDefinitionException(file + ".md: 첫 줄은 --- 여야 합니다");
        int end = t.indexOf("\n---", 4);
        if (end < 0) throw new AgentDefinitionException(file + ".md: 머리말을 닫는 --- 가 없습니다");
        String body = t.substring(end + 4).strip();
        Object parsed;
        try {
            parsed = new Yaml(new SafeConstructor(new LoaderOptions())).load(t.substring(4, end));
        } catch (RuntimeException e) {
            throw new AgentDefinitionException(file + ".md: 머리말(YAML)을 읽지 못했습니다: " + e.getMessage());
        }
        if (!(parsed instanceof Map<?, ?> head)) throw new AgentDefinitionException(file + ".md: 머리말이 비어 있습니다");
        JsonNode h = json.valueToTree(head);
        String name = h.path("name").asText(file);
        String model = h.path("model").asText("");
        if (model.isBlank()) throw new AgentDefinitionException(file + ".md: model 이 필요합니다");
        if (!h.path("tools").isArray()) throw new AgentDefinitionException(file + ".md: tools 는 도구 이름 목록이어야 합니다");
        List<String> tools = new ArrayList<>();
        h.get("tools").forEach(x -> tools.add(x.asText()));
        if (tools.contains("submit_verdict")) throw new AgentDefinitionException(file + ".md: submit_verdict 는 자동으로 더해집니다. tools 에 적지 않습니다");
        JsonNode schema = h.path("verdictSchema");
        if (!schema.isObject() || !"object".equals(schema.path("type").asText())) throw new AgentDefinitionException(file + ".md: verdictSchema 는 type: object 인 JSON Schema 여야 합니다");
        if (body.isBlank()) throw new AgentDefinitionException(file + ".md: 시스템 글(머리말 아래)이 비어 있습니다");
        JsonNode b = h.path("budget");
        AgentBudgetDto d0 = AgentBudgetDto.DEFAULT;
        AgentBudgetDto budget = new AgentBudgetDto(b.path("maxSteps").asInt(d0.maxSteps()), b.path("maxToolCalls").asInt(d0.maxToolCalls()),
                b.path("maxTokens").asLong(d0.maxTokens()), b.path("maxSeconds").asInt(d0.maxSeconds()));
        String effort = h.path("effort").asText("");
        return new AgentDefinitionDto(name, model, effort.isBlank() ? null : effort, h.path("maxOutputTokens").asInt(4000), tools, budget, schema, body);
    }
}
