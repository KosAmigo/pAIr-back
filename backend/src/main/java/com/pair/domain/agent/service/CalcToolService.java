package com.pair.domain.agent.service;

import static com.pair.domain.agent.service.AgentTextService.DEFAULT_LIMIT;
import static com.pair.domain.agent.service.AgentTextService.clip;
import static com.pair.domain.agent.service.AgentTextService.opt;
import static com.pair.domain.agent.service.AgentTextService.req;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.exception.AgentToolException;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.domain.taskgen.dto.DevDraftDto;
import com.pair.domain.taskgen.service.BizTableService;
import com.pair.domain.taskgen.service.CalcParserService;

/**
 * 계산 도구(읽기 전용): 과제 CSV 자료에서 값을 찾고(query_csv), 검산식을 계산한다(calc).
 * 과제 생성의 검산식 파서(CalcParserService)와 CSV 읽기(BizTableService)를 그대로 쓰므로, 생성 때와 같은 방식으로 다시 계산한다.
 */
@Service
public class CalcToolService implements AgentToolService {

    private static final int ROWS_MAX = 40;

    private final TaskDefRepository defs;

    public CalcToolService(TaskDefRepository defs) {
        this.defs = defs;
    }

    @Override
    public List<AgentToolDto> tools() {
        return List.of(
                new AgentToolDto("query_csv",
                        "Look up rows in a CSV material of the task. 'where' is conditions joined by ';' like \"product=A;month=2026-10\" (exact match on trimmed cells; empty means all rows). With 'column' it also lists that column's values and their sum.",
                        "{\"type\":\"object\",\"properties\":{\"taskCode\":{\"type\":\"string\"},\"path\":{\"type\":\"string\"},\"where\":{\"type\":\"string\"},\"column\":{\"type\":\"string\"}},\"required\":[\"taskCode\",\"path\"],\"additionalProperties\":false}",
                        this::queryCsv),
                new AgentToolDto("calc",
                        "Evaluate an arithmetic expression exactly. Supports numbers, + - * /, parentheses, round(x) / round(x, digits), and v(\"자료/file.csv\", \"col=val;col=val\", \"column\") which reads one numeric cell of the task's CSV.",
                        "{\"type\":\"object\",\"properties\":{\"taskCode\":{\"type\":\"string\"},\"expr\":{\"type\":\"string\"}},\"required\":[\"taskCode\",\"expr\"],\"additionalProperties\":false}",
                        this::calc));
    }

    String queryCsv(JsonNode args) {
        String path = req(args, "path");
        String where = opt(args, "where");
        String column = opt(args, "column");
        List<List<String>> rows = BizTableService.parseCsv(csvText(req(args, "taskCode"), path));
        if (rows.isEmpty()) return "(empty file)";
        List<String> head = rows.getFirst().stream().map(String::strip).toList();
        List<int[]> cols = new ArrayList<>();
        List<String> vals = new ArrayList<>();
        for (String cond : where == null ? new String[0] : where.split(";")) {
            if (cond.isBlank()) continue;
            String[] kv = cond.split("=", 2);
            if (kv.length != 2) throw new AgentToolException("Bad condition (use col=value): " + cond);
            int k = head.indexOf(kv[0].strip());
            if (k < 0) throw new AgentToolException("No such column '" + kv[0].strip() + "'. Columns: " + String.join(", ", head));
            cols.add(new int[] {k});
            vals.add(kv[1].strip());
        }
        int target = -1;
        if (column != null) {
            target = head.indexOf(column.strip());
            if (target < 0) throw new AgentToolException("No such column '" + column.strip() + "'. Columns: " + String.join(", ", head));
        }
        StringBuilder sb = new StringBuilder("columns: " + String.join(" | ", head) + "\n");
        int hits = 0;
        double sum = 0;
        int numeric = 0;
        List<String> values = new ArrayList<>();
        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            boolean ok = true;
            for (int i = 0; i < cols.size() && ok; i++) ok = cols.get(i)[0] < row.size() && row.get(cols.get(i)[0]).strip().equals(vals.get(i));
            if (!ok) continue;
            hits++;
            if (hits <= ROWS_MAX) sb.append("row ").append(r).append(": ").append(String.join(" | ", row)).append('\n');
            if (target >= 0 && target < row.size()) {
                values.add(row.get(target).strip());
                Double n = BizTableService.num(row.get(target));
                if (n != null) {
                    sum += n;
                    numeric++;
                }
            }
        }
        sb.append(hits).append(" matching row(s)").append(hits > ROWS_MAX ? " (first " + ROWS_MAX + " shown)" : "").append('\n');
        if (target >= 0) {
            sb.append("'").append(column.strip()).append("' values: ").append(clip(String.join(", ", values), 1500)).append('\n');
            if (numeric > 0) sb.append("numeric count=").append(numeric).append(" sum=").append(plain(sum)).append('\n');
        }
        return clip(sb.toString().stripTrailing(), DEFAULT_LIMIT);
    }

    String calc(JsonNode args) {
        String code = req(args, "taskCode");
        String expr = req(args, "expr");
        List<DevDraftDto.FileDraft> csv = new ArrayList<>();
        for (Map.Entry<String, String> e : materials(code).entrySet()) {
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
        } catch (NoSuchElementException e) {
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

    /** 1234.0 → "1234", 소수는 불필요한 0 없이 */
    static String plain(double v) {
        BigDecimal b = BigDecimal.valueOf(v).stripTrailingZeros();
        return b.scale() < 0 ? b.setScale(0, RoundingMode.UNNECESSARY).toPlainString() : b.toPlainString();
    }
}
