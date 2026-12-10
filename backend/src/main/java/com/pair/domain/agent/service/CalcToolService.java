package com.pair.domain.agent.service;

import static com.pair.domain.agent.service.AgentTextService.opt;
import static com.pair.domain.agent.service.AgentTextService.req;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.exception.AgentToolException;
import com.pair.domain.task.exception.TaskNotFoundException;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.service.BizTableService;
import com.pair.domain.taskgen.service.CalcParserService;

/**
 * 도구 묶음 calc. 생성 때와 같은 방식으로 다시 계산하려고 CalcParserService 와 BizTableService 를 그대로 쓴다.
 * 쓰는 곳: 수정 에이전트(예정)와 시험용 attempt-reader-test 의 등록 도구(taskCode 로 과제를 찾음), 검수와 판정 갈림 에이전트의 실행 때 넘기는 calc(tool(materials), 이미 가진 자료로 계산).
 * 등록 도구 query_csv 는 수정 에이전트용이고 계산은 CsvQueryService 와 같다
 */
@Service
@RequiredArgsConstructor
public class CalcToolService implements AgentToolService {

    private static final int ROWS_MAX = 40;
    private static final String DESCRIPTION = "Evaluate an arithmetic expression exactly. Supports numbers, + - * /, parentheses, round(x) / round(x, digits), and v(\"자료/file.csv\", \"col=val;col=val\", \"column\") which reads one numeric cell of the task's CSV.";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final TaskDefRepository defs;

    @Override
    public List<AgentToolDto> tools() {
        return List.of(
                new AgentToolDto("query_csv",
                        "Look up rows in a CSV material of the task. 'where' is conditions joined by ';' like \"product=A;month=2026-10\" (exact match on trimmed cells; empty means all rows). With 'column' it also lists that column's values and their sum.",
                        "{\"type\":\"object\",\"properties\":{\"taskCode\":{\"type\":\"string\"},\"path\":{\"type\":\"string\"},\"where\":{\"type\":\"string\"},\"column\":{\"type\":\"string\"}},\"required\":[\"taskCode\",\"path\"],\"additionalProperties\":false}",
                        this::queryCsv),
                new AgentToolDto("calc", DESCRIPTION,
                        "{\"type\":\"object\",\"properties\":{\"taskCode\":{\"type\":\"string\"},\"expr\":{\"type\":\"string\"}},\"required\":[\"taskCode\",\"expr\"],\"additionalProperties\":false}",
                        this::calc));
    }

    String queryCsv(JsonNode args) {
        String where = opt(args, "where");
        String column = opt(args, "column");
        String csv = csvText(req(args, "taskCode"), req(args, "path"));
        ObjectNode q = JSON.createObjectNode().put("limit", ROWS_MAX);
        ArrayNode filters = q.putArray("filters");
        for (String cond : where == null ? new String[0] : where.split(";")) {
            if (cond.isBlank()) continue;
            String[] kv = cond.split("=", 2);
            if (kv.length != 2) throw new AgentToolException("Bad condition (use col=value): " + cond);
            filters.addObject().put("column", kv[0].strip()).put("op", "=").put("value", kv[1].strip());
        }
        String rows = CsvQueryService.query(csv, q);
        if (column == null) return rows;
        q.put("column", column.strip()).put("aggregate", "sum");
        return rows + "\n" + CsvQueryService.query(csv, q);
    }

    String calc(JsonNode args) {
        return evaluate(req(args, "expr"), materials(req(args, "taskCode")));
    }

    /** 과제 코드 없이, 이미 가진 자료(경로 → 본문)로 계산하는 calc. 검수와 판정 갈림 에이전트가 쓴다 */
    public static AgentToolDto tool(Map<String, String> materials) {
        return new AgentToolDto("calc", DESCRIPTION,
                "{\"type\":\"object\",\"properties\":{\"expr\":{\"type\":\"string\"}},\"required\":[\"expr\"],\"additionalProperties\":false}",
                a -> evaluate(req(a, "expr"), materials));
    }

    private static String evaluate(String expr, Map<String, String> materials) {
        List<DevDraftDto.FileDraft> csv = new ArrayList<>();
        for (Map.Entry<String, String> e : materials.entrySet()) {
            if (e.getKey().toLowerCase().endsWith(".csv")) csv.add(new DevDraftDto.FileDraft(e.getKey(), e.getValue()));
        }
        try {
            return plain(CalcParserService.eval(expr, new BizTableService(csv)));
        } catch (IllegalArgumentException e) {
            throw new AgentToolException("Cannot evaluate: " + e.getMessage());
        }
    }

    private Map<String, String> materials(String code) {
        try {
            return defs.materials(code);
        } catch (TaskNotFoundException e) {
            throw new AgentToolException("Task not found: " + code + " (use the original task code)");
        }
    }

    private String csvText(String code, String path) {
        Map<String, String> all = materials(code);
        String text = all.get(path);
        if (text == null) {
            List<String> csv = all.keySet().stream().filter(p -> p.toLowerCase().endsWith(".csv")).toList();
            throw new AgentToolException("No such CSV material: " + path + ". CSV files: " + (csv.isEmpty() ? "(none)" : String.join(", ", csv)));
        }
        return text;
    }

    static String plain(double v) {
        BigDecimal b = BigDecimal.valueOf(v).stripTrailingZeros();
        return b.scale() < 0 ? b.setScale(0, RoundingMode.UNNECESSARY).toPlainString() : b.toPlainString();
    }
}
