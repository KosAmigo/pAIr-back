package com.pair.domain.agent.service;

import static com.pair.domain.agent.service.AgentTextService.DEFAULT_LIMIT;
import static com.pair.domain.agent.service.AgentTextService.clip;
import static com.pair.domain.agent.service.AgentTextService.opt;
import static com.pair.domain.agent.service.AgentTextService.optInt;
import static com.pair.domain.agent.service.AgentTextService.req;

import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.dto.ReviewMaterialDto;
import com.pair.domain.agent.exception.AgentToolException;

/**
 * 도구 묶음 material(자료 읽기: list_files, read_file, search_text, csv_query)과 calc. 한 번의 검수가 읽을 글(ReviewMaterialDto)을 받아 만든다.
 * 글의 출처는 저장된 과제(DB)든 생성 중인 초안이든 상관없다. 과제 글을 고치지 않고, 돌려주는 글은 자료일 뿐이다.
 * 쓰는 곳: 일관성 검수(전부). 판정 갈림 비개발은 lookupTools 의 search_text, csv_query 와 calc 만 더 받는다
 */
public final class ReviewToolService {

    /** 실행 때 넘기는 도구 묶음 이름(정의의 toolsets) */
    public static final List<String> TOOLSETS = List.of("material", "calc");

    private static final int MAX_MATCHES = 40;
    private static final String LIST_HINT = "Use list_files to see the files.";

    private ReviewToolService() {
    }

    public static List<AgentToolDto> tools(ReviewMaterialDto m) {
        return List.of(
                new AgentToolDto("list_files",
                        "List the files and task texts the candidate sees (path, characters, lines; CSV files also show their header row). Paths starting with 'task/' are the task description, requirements and questions.",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}",
                        a -> list(m)),
                new AgentToolDto("read_file",
                        "Read one file with line numbers. Prefer search_text or csv_query first to find where a number or date appears, then read only that range with fromLine and toLine (whole-file reads of long files are truncated and waste steps). PDF text has a '--- N쪽 ---' line before each page.",
                        "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"},\"fromLine\":{\"type\":\"integer\",\"minimum\":1},\"toLine\":{\"type\":\"integer\",\"minimum\":1}},\"required\":[\"path\"],\"additionalProperties\":false}",
                        a -> AgentTextService.numberedLines(text(m, req(a, "path"), LIST_HINT),optInt(a, "fromLine"), optInt(a, "toLine"), DEFAULT_LIMIT * 2)),
                lookupTools(m, LIST_HINT).get(0), lookupTools(m, LIST_HINT).get(1), CalcToolService.tool(m.files()));
    }

    /** 자료를 찾고 세는 도구(search_text, csv_query). 판정 갈림 에이전트도 같은 구현을 쓴다. listHint 는 없는 파일 오류에 붙는 안내 */
    public static List<AgentToolDto> lookupTools(ReviewMaterialDto m, String listHint) {
        return List.of(
                new AgentToolDto("search_text",
                        "Find a phrase in every file (or one path). Case and whitespace are ignored unless regex is true. Returns path:line| text for up to " + MAX_MATCHES + " matches. Use it FIRST for every number, date or name: search the value itself to find every other place that states it, and use the line numbers it returns for read_file. Several searches in one turn run together.",
                        "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"},\"path\":{\"type\":\"string\"},\"regex\":{\"type\":\"boolean\"}},\"required\":[\"query\"],\"additionalProperties\":false}",
                        a -> search(m, req(a, "query"), opt(a, "path"), a.path("regex").asBoolean(false), listHint)),
                new AgentToolDto("csv_query",
                        "Compute over a CSV file deterministically (never count or add numbers yourself). Filters (column, op, value) narrow the rows; aggregate is rows (default), count, sum, avg, min, max or distinct (the last four need column); groupBy splits the result by a column. Thousands separators and units like 원 or % are ignored in numbers. Row numbers are file line numbers (header is line 1).",
                        CsvQueryService.SCHEMA,
                        a -> CsvQueryService.query(text(m, req(a, "path"), listHint), a)));
    }

    public static String list(ReviewMaterialDto m) {
        if (m.files().isEmpty()) return "(no files)";
        StringBuilder sb = new StringBuilder();
        for (String p : m.paths()) {
            String t = m.text(p);
            sb.append(p).append(" (").append(t.length()).append(" chars, ").append(t.isEmpty() ? 0 : t.split("\\R", -1).length).append(" lines)");
            if (p.endsWith(".csv")) sb.append(" header: ").append(t.lines().findFirst().orElse(""));
            sb.append('\n');
        }
        return sb.toString().stripTrailing();
    }

    private static String text(ReviewMaterialDto m, String path, String listHint) {
        String t = m.text(path.strip());
        if (t == null) throw new AgentToolException("No such file: " + path + ". " + listHint);
        return t;
    }

    static String search(ReviewMaterialDto m, String query, String onlyPath, boolean regex, String listHint) {
        Pattern p;
        try {
            p = regex ? Pattern.compile(query, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE) : null;
        } catch (PatternSyntaxException e) {
            throw new AgentToolException("Invalid regex: " + e.getDescription());
        }
        String needle = squash(query);
        if (!regex && needle.isEmpty()) throw new AgentToolException("query must not be blank");
        List<String> paths = onlyPath == null ? m.paths() : List.of(onlyPath.strip());
        StringBuilder sb = new StringBuilder();
        int found = 0;
        for (String path : paths) {
            String[] lines = text(m, path, listHint).split("\\R", -1);
            for (int i = 0; i < lines.length; i++) {
                boolean hit = regex ? p.matcher(lines[i]).find() : squash(lines[i]).contains(needle);
                if (!hit) continue;
                if (++found <= MAX_MATCHES) sb.append(path).append(':').append(i + 1).append("| ").append(clip(lines[i].strip(), 300)).append('\n');
            }
        }
        if (found == 0) return "(no matches)";
        if (found > MAX_MATCHES) sb.append("... ").append(found - MAX_MATCHES).append(" more matches; narrow the query or pass path\n");
        return sb.toString().stripTrailing();
    }

    /** 대소문자와 공백을 무시하고 비교하려고 소문자로 바꾸고 공백을 뺀다 */
    static String squash(String s) {
        return s.toLowerCase().replaceAll("\\s+", "");
    }
}
