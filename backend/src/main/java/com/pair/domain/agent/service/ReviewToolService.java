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
 * 검수 에이전트의 읽기 전용 도구(list_files, read_file, search_text, csv_query). 한 번의 검수가 읽을 글(ReviewMaterialDto)을 받아 만든다.
 * 글의 출처는 저장된 과제(DB)든 생성 중인 초안이든 상관없다. 과제 글을 고치지 않고, 돌려주는 글은 자료일 뿐이다
 */
public final class ReviewToolService {

    private static final int MAX_MATCHES = 40;

    private ReviewToolService() {
    }

    public static List<AgentToolDto> tools(ReviewMaterialDto m) {
        return List.of(
                new AgentToolDto("list_files",
                        "List the files and task texts the candidate sees (path, characters, lines; CSV files also show their header row). Paths starting with 'task/' are the task description, requirements and questions.",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}",
                        a -> list(m)),
                new AgentToolDto("read_file",
                        "Read one file with line numbers (use fromLine and toLine to limit; long files are truncated). PDF text has a '--- N쪽 ---' line before each page.",
                        "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"},\"fromLine\":{\"type\":\"integer\",\"minimum\":1},\"toLine\":{\"type\":\"integer\",\"minimum\":1}},\"required\":[\"path\"],\"additionalProperties\":false}",
                        a -> AgentTextService.numberedLines(text(m, req(a, "path")), optInt(a, "fromLine"), optInt(a, "toLine"), DEFAULT_LIMIT * 2)),
                new AgentToolDto("search_text",
                        "Find a phrase in every file (or one path). Case and whitespace are ignored unless regex is true. Returns path:line| text for up to " + MAX_MATCHES + " matches. Use it to find every place that mentions the same name, number or date.",
                        "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"},\"path\":{\"type\":\"string\"},\"regex\":{\"type\":\"boolean\"}},\"required\":[\"query\"],\"additionalProperties\":false}",
                        a -> search(m, req(a, "query"), opt(a, "path"), a.path("regex").asBoolean(false))),
                new AgentToolDto("csv_query",
                        "Compute over a CSV file deterministically (never count or add numbers yourself). Filters (column, op, value) narrow the rows; aggregate is rows (default), count, sum, avg, min, max or distinct (the last four need column); groupBy splits the result by a column. Thousands separators and units like 원 or % are ignored in numbers. Row numbers are file line numbers (header is line 1).",
                        CsvQueryService.SCHEMA,
                        a -> CsvQueryService.query(text(m, req(a, "path")), a)));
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

    private static String text(ReviewMaterialDto m, String path) {
        String t = m.text(path.strip());
        if (t == null) throw new AgentToolException("No such file: " + path + ". Use list_files to see the files.");
        return t;
    }

    static String search(ReviewMaterialDto m, String query, String onlyPath, boolean regex) {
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
            String[] lines = text(m, path).split("\\R", -1);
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
