package com.pair.domain.scoring.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 평가 전용: RDS 내보내기(jsonl)의 과제 행을 테스트 H2 에 넣는다. 운영 DB 에는 접속하지 않는다.
 * 열 이름이 내보내기 키와 같은 것만 넣고, 과제 코드 목록에 든 과제와 그 하위 행만 읽는다.
 */
final class SplitEvalExportLoader {

    private SplitEvalExportLoader() {
    }

    static void load(JdbcTemplate jdbc, ObjectMapper json, Path dir, Set<String> codes) throws IOException {
        Set<Long> taskIds = new HashSet<>();
        Set<Long> questionIds = new HashSet<>();
        Set<Long> fileIds = new HashSet<>();
        insert(jdbc, json, dir.resolve("tasks.jsonl"), r -> {
            if (!codes.contains(r.path("code").asText())) return false;
            taskIds.add(r.path("task_id").asLong());
            return true;
        });
        insert(jdbc, json, dir.resolve("task_files.jsonl"), r -> {
            if (!taskIds.contains(r.path("task_id").asLong())) return false;
            fileIds.add(r.path("task_file_id").asLong());
            return true;
        });
        insert(jdbc, json, dir.resolve("task_questions.jsonl"), r -> {
            if (!taskIds.contains(r.path("task_id").asLong())) return false;
            questionIds.add(r.path("question_id").asLong());
            return true;
        });
        insert(jdbc, json, dir.resolve("question_choices.jsonl"), r -> questionIds.contains(r.path("question_id").asLong()));
        insert(jdbc, json, dir.resolve("short_answer_keys.jsonl"), r -> questionIds.contains(r.path("question_id").asLong()));
        insert(jdbc, json, dir.resolve("question_sources.jsonl"), r -> questionIds.contains(r.path("question_id").asLong()));
        insert(jdbc, json, dir.resolve("document_pages.jsonl"), r -> fileIds.contains(r.path("task_file_id").asLong()));
    }

    private static void insert(JdbcTemplate jdbc, ObjectMapper json, Path file, java.util.function.Predicate<JsonNode> keep) throws IOException {
        String table = file.getFileName().toString().replace(".jsonl", "");
        Set<String> columns = new HashSet<>(jdbc.queryForList(
                "select lower(column_name) from information_schema.columns where lower(table_name) = ?", String.class, table));
        Set<String> jsonColumns = new HashSet<>(jdbc.queryForList(
                "select lower(column_name) from information_schema.columns where lower(table_name) = ? and upper(data_type) = 'JSON'", String.class, table));
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank()) continue;
            JsonNode row = json.readTree(line);
            if (!keep.test(row)) continue;
            List<String> names = new ArrayList<>();
            List<Object> values = new ArrayList<>();
            row.fields().forEachRemaining(f -> {
                if (!columns.contains(f.getKey())) return;
                names.add(f.getKey());
                JsonNode v = f.getValue();
                values.add(v.isNull() ? null : v.isNumber() ? v.numberValue() : v.isBoolean() ? v.booleanValue() : v.asText());
            });
            String sql = "insert into " + table + " (" + String.join(",", names) + ") values (" + String.join(",", names.stream().map(n -> jsonColumns.contains(n) ? "? format json" : "?").toList()) + ")";
            jdbc.update(sql, values.toArray());
        }
    }
}
