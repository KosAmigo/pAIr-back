package com.pair.domain.agent.service;

import static com.pair.domain.agent.service.AgentTextService.clip;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.agent.exception.AgentToolException;

/**
 * csv_query 도구의 계산(결정적, 읽기 전용). 첫 줄은 머리글. 줄 번호는 파일의 줄 번호(머리글이 1)다.
 * 모델이 숫자를 직접 세지 않고 필터, 개수, 합계, 최소·최대, 평균, 서로 다른 값을 코드로 얻게 한다. 따옴표 안의 줄바꿈은 지원하지 않는다
 */
public final class CsvQueryService {

    public static final String SCHEMA = "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"},"
            + "\"filters\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"column\":{\"type\":\"string\"},"
            + "\"op\":{\"type\":\"string\",\"enum\":[\"=\",\"!=\",\">\",\">=\",\"<\",\"<=\",\"contains\"]},\"value\":{\"type\":\"string\"}},"
            + "\"required\":[\"column\",\"op\",\"value\"],\"additionalProperties\":false}},"
            + "\"aggregate\":{\"type\":\"string\",\"enum\":[\"rows\",\"count\",\"sum\",\"avg\",\"min\",\"max\",\"distinct\"]},"
            + "\"column\":{\"type\":\"string\"},\"groupBy\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":100}},"
            + "\"required\":[\"path\"],\"additionalProperties\":false}";

    private static final int DEFAULT_LIMIT = 20;

    private CsvQueryService() {
    }

    public static String query(String csv, JsonNode args) {
        List<List<String>> table = parse(csv);
        if (table.isEmpty()) throw new AgentToolException("The CSV file is empty.");
        List<String> header = table.getFirst();
        List<Row> rows = new ArrayList<>();
        for (int i = 1; i < table.size(); i++) rows.add(new Row(i + 1, table.get(i)));

        List<Row> matched = new ArrayList<>(rows);
        for (JsonNode f : args.path("filters")) {
            int col = column(header, f.path("column").asText());
            String op = f.path("op").asText();
            String value = f.path("value").asText();
            matched.removeIf(r -> !test(r.cell(col), op, value));
        }
        String aggregate = args.path("aggregate").asText("rows");
        int limit = args.path("limit").asInt(DEFAULT_LIMIT);
        String groupBy = args.path("groupBy").asText("");
        int valueCol = args.hasNonNull("column") ? column(header, args.get("column").asText()) : -1;
        String head = "matched " + matched.size() + " of " + rows.size() + " rows\n";

        if ("rows".equals(aggregate)) {
            StringBuilder sb = new StringBuilder(head);
            for (Row r : matched.stream().limit(limit).toList()) sb.append(r.line).append("| ").append(String.join(",", r.cells)).append('\n');
            if (matched.size() > limit) sb.append("... ").append(matched.size() - limit).append(" more rows (raise limit or add filters)\n");
            return clip(sb.toString().stripTrailing(), 8000);
        }
        if (groupBy.isEmpty()) return head + aggregate(aggregate, matched, valueCol, header);
        int g = column(header, groupBy);
        Map<String, List<Row>> groups = new LinkedHashMap<>();
        for (Row r : matched) groups.computeIfAbsent(r.cell(g), k -> new ArrayList<>()).add(r);
        StringBuilder sb = new StringBuilder(head);
        groups.entrySet().stream().limit(limit).forEach(e -> sb.append(groupBy).append('=').append(e.getKey()).append(": ").append(aggregate(aggregate, e.getValue(), valueCol, header)).append('\n'));
        if (groups.size() > limit) sb.append("... ").append(groups.size() - limit).append(" more groups\n");
        return clip(sb.toString().stripTrailing(), 8000);
    }

    private static String aggregate(String fn, List<Row> rows, int col, List<String> header) {
        if ("count".equals(fn)) return "count=" + rows.size();
        if (col < 0) throw new AgentToolException("aggregate '" + fn + "' needs the column argument. Columns: " + String.join(", ", header));
        String name = fn + "(" + header.get(col) + ")";
        if ("distinct".equals(fn)) {
            LinkedHashSet<String> values = new LinkedHashSet<>();
            rows.forEach(r -> values.add(r.cell(col)));
            return name + " = " + values.size() + " values: " + clip(String.join(" | ", values.stream().limit(50).toList()), 1500);
        }
        List<BigDecimal> nums = new ArrayList<>();
        for (Row r : rows) {
            BigDecimal n = number(r.cell(col));
            if (n != null) nums.add(n);
        }
        if (nums.isEmpty()) return name + " = (no numeric values among " + rows.size() + " rows)";
        String skipped = nums.size() < rows.size() ? " (" + (rows.size() - nums.size()) + " non-numeric cells skipped)" : "";
        BigDecimal result = switch (fn) {
            case "sum" -> nums.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            case "avg" -> nums.stream().reduce(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal.valueOf(nums.size()), 4, RoundingMode.HALF_UP);
            case "min" -> nums.stream().reduce(nums.getFirst(), BigDecimal::min);
            case "max" -> nums.stream().reduce(nums.getFirst(), BigDecimal::max);
            default -> throw new AgentToolException("Unknown aggregate: " + fn);
        };
        return name + " = " + result.stripTrailingZeros().toPlainString() + " over " + nums.size() + " numbers" + skipped;
    }

    private static int column(List<String> header, String name) {
        String want = name.strip();
        for (int i = 0; i < header.size(); i++) if (header.get(i).strip().equalsIgnoreCase(want)) return i;
        throw new AgentToolException("No such column: " + name + ". Columns: " + String.join(", ", header));
    }

    private static boolean test(String cell, String op, String value) {
        if ("contains".equals(op)) return cell.toLowerCase().contains(value.toLowerCase());
        BigDecimal a = number(cell), b = number(value);
        int cmp;
        if (a != null && b != null) cmp = a.compareTo(b);
        else if ("=".equals(op) || "!=".equals(op)) cmp = cell.strip().equalsIgnoreCase(value.strip()) ? 0 : 1;
        else return false;
        return switch (op) {
            case "=" -> cmp == 0;
            case "!=" -> cmp != 0;
            case ">" -> cmp > 0;
            case ">=" -> cmp >= 0;
            case "<" -> cmp < 0;
            default -> cmp <= 0;
        };
    }

    /** 천 단위 쉼표, 공백, 단위(원, %)를 떼고 읽는다. 숫자가 아니면 null */
    static BigDecimal number(String s) {
        if (s == null) return null;
        String t = s.strip().replace(",", "").replace("원", "").replace("%", "").strip();
        if (t.isEmpty() || !t.matches("[-+]?\\d+(\\.\\d+)?")) return null;
        return new BigDecimal(t);
    }

    static List<List<String>> parse(String csv) {
        List<List<String>> out = new ArrayList<>();
        for (String line : csv.replace("\r\n", "\n").split("\n", -1)) {
            if (line.isBlank()) continue;
            out.add(cells(line));
        }
        return out;
    }

    private static List<String> cells(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else if (c == '"') quoted = false;
                else cur.append(c);
            } else if (c == '"') quoted = true;
            else if (c == ',') {
                cells.add(cur.toString());
                cur.setLength(0);
            } else cur.append(c);
        }
        cells.add(cur.toString());
        return cells;
    }

    private record Row(int line, List<String> cells) {
        String cell(int i) {
            return i < cells.size() ? cells.get(i) : "";
        }
    }
}
