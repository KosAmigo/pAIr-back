package com.pair.domain.taskgen.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.taskgen.dto.GenCheckResultDto;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 생성 중 에이전트 수정의 오프라인 평가 1단계(모델 호출 없음, 비용 0): 저장된 비개발 과제 보고서(RDS 내보내기 JSONL)에서 실제 "다시 쓰기" 사건을 모아
 * 에이전트가 고칠 수 있는 사건(GenFixService.fixable)과 못 고치는 사건으로 나누고, 다시 쓰기 뒤 같은 검사가 통과했는지와 다시 쓰기 비용(어림)을 센다.
 * 환경 변수: PAIR_GENFIX_EXPORT(내보내기 폴더), PAIR_GENFIX_OUT(결과 폴더, 기본 build/genfix-eval). 결과는 커밋하지 않는다
 */
@EnabledIfEnvironmentVariable(named = "PAIR_GENFIX_EXPORT", matches = ".+")
@Tag("slow")
class GenFixBaselineLiveTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private List<JsonNode> lines(Path file) throws IOException {
        List<JsonNode> out = new ArrayList<>();
        for (String l : Files.readAllLines(file, StandardCharsets.UTF_8)) if (!l.isBlank()) out.add(mapper.readTree(l));
        return out;
    }

    @Test
    void rewriteEvents() throws IOException {
        Path dir = Path.of(System.getenv("PAIR_GENFIX_EXPORT"));
        Path out = Path.of(System.getenv().getOrDefault("PAIR_GENFIX_OUT", "build/genfix-eval"));
        Files.createDirectories(out);
        Map<Long, JsonNode> tasks = new HashMap<>();
        for (JsonNode t : lines(dir.resolve("tasks.jsonl"))) tasks.put(t.get("task_id").asLong(), t);

        StringBuilder csv = new StringBuilder("code,createdAt,event,kind,failedChecks,fixable,repassed,rewriteEstimateUsd,finalPassed\n");
        int events = 0, fixableEvents = 0, fixableRepass = 0, otherRepass = 0, other = 0;
        double fixableCost = 0, otherCost = 0;
        Map<String, Integer> fixableNames = new HashMap<>(), otherNames = new HashMap<>();
        int bizReports = 0;
        for (JsonNode f : lines(dir.resolve("task_files.jsonl"))) {
            if (!f.get("path").asText().endsWith("report.json")) continue;
            JsonNode t = tasks.get(f.get("task_id").asLong());
            if (t == null || !"BIZ".equals(t.get("track").asText())) continue;
            bizReports++;
            JsonNode rep = mapper.readTree(f.get("content").asText());
            JsonNode gates = rep.path("details").path("gates");
            JsonNode attempts = rep.path("attemptLog");
            JsonNode estimates = rep.path("details").path("cost").path("estimates");
            int n = 0;
            for (JsonNode r : gates.path("regenerations")) {
                n++;
                List<GenCheckResultDto> failed = new ArrayList<>();
                for (JsonNode b : r.path("because")) failed.add(new GenCheckResultDto(b.path("name").asText(), false, b.path("detail").asText()));
                if (failed.isEmpty()) continue;
                boolean fixable = GenFixService.fixable(failed);
                boolean repassed = attemptPassesThose(attempts, n + 1, failed);
                double cost = n - 1 < estimates.size() ? estimates.get(n - 1).path("estimateUsd").asDouble() : 0;
                events++;
                if (fixable) {
                    fixableEvents++;
                    if (repassed) fixableRepass++;
                    fixableCost += cost;
                    failed.forEach(c -> fixableNames.merge(c.name(), 1, Integer::sum));
                } else {
                    other++;
                    if (repassed) otherRepass++;
                    otherCost += cost;
                    failed.forEach(c -> otherNames.merge(c.name(), 1, Integer::sum));
                }
                csv.append(t.get("code").asText()).append(',').append(t.get("created_at").asText()).append(',').append(n).append(',').append(r.path("kind").asText()).append(",\"")
                        .append(String.join(" | ", failed.stream().map(GenCheckResultDto::name).toList()).replace("\"", "'")).append("\",").append(fixable).append(',').append(repassed)
                        .append(',').append(String.format(java.util.Locale.ROOT, "%.4f", cost)).append(',').append(rep.path("passed").asBoolean()).append('\n');
            }
        }
        StringBuilder md = new StringBuilder("# 비개발 다시 쓰기 사건 기준선 (RDS 내보내기 12-09)\n\n");
        md.append("- 비개발 보고서 ").append(bizReports).append("개, 다시 쓰기 사건 ").append(events).append("건\n");
        md.append(String.format(java.util.Locale.ROOT, "- 에이전트가 고칠 수 있는 사건 %d건: 다시 쓴 뒤 같은 검사 통과 %d건, 다시 쓰기 비용 어림 합 $%.3f (건당 $%.3f)%n", fixableEvents, fixableRepass, fixableCost,
                fixableEvents == 0 ? 0 : fixableCost / fixableEvents));
        md.append(String.format(java.util.Locale.ROOT, "- 못 고치는 사건 %d건: 통과 %d건, 비용 어림 합 $%.3f%n", other, otherRepass, otherCost));
        md.append("\n## 고칠 수 있는 사건의 검사 이름\n");
        fixableNames.forEach((k, v) -> md.append("- ").append(k).append(": ").append(v).append('\n'));
        md.append("\n## 못 고치는 사건의 검사 이름\n");
        otherNames.forEach((k, v) -> md.append("- ").append(k).append(": ").append(v).append('\n'));
        // 끝내 통과하지 못한 비개발 작업: 마지막 실패가 모두 에이전트가 고칠 수 있는 글 지적이었던 것(에이전트가 있었다면 살릴 수 있었던 범위)
        int failedJobs = 0, failedFixable = 0;
        Map<String, Integer> lastNames = new HashMap<>();
        for (JsonNode j : lines(dir.resolve("task_gen_jobs.jsonl"))) {
            if (j.path("passed").asBoolean(true) || !j.path("checks").isTextual()) continue;
            JsonNode form = mapper.readTree(j.path("form").asText("{}"));
            if (!"BIZ".equals(form.path("track").asText())) continue;
            List<GenCheckResultDto> failed = new ArrayList<>();
            for (JsonNode c : mapper.readTree(j.get("checks").asText())) {
                if (c.path("ok").asBoolean(true) || "warn".equals(c.path("level").asText()) || "info".equals(c.path("level").asText())) continue;
                failed.add(new GenCheckResultDto(c.path("name").asText(), false, c.path("detail").asText()));
            }
            if (failed.isEmpty()) continue;
            failedJobs++;
            if (GenFixService.fixable(failed)) failedFixable++;
            failed.forEach(c -> lastNames.merge(c.name(), 1, Integer::sum));
        }
        md.append("\n## 끝내 통과하지 못한 비개발 작업\n");
        md.append("- ").append(failedJobs).append("건 중 마지막 실패가 모두 에이전트가 고칠 수 있는 글 지적이었던 것: ").append(failedFixable).append("건\n");
        lastNames.forEach((k, v) -> md.append("  - ").append(k).append(": ").append(v).append('\n'));
        Files.writeString(out.resolve("baseline.md"), md.toString(), StandardCharsets.UTF_8);
        Files.writeString(out.resolve("baseline-events.csv"), csv.toString(), StandardCharsets.UTF_8);
    }

    /** number 번째 시도에서 failed 의 검사 이름이 실패(fail)로 남아 있지 않은가. 그 시도가 기록에 없으면 false */
    private static boolean attemptPassesThose(JsonNode attempts, int number, List<GenCheckResultDto> failed) {
        for (JsonNode a : attempts) {
            if (a.path("number").asInt() != number) continue;
            for (JsonNode p : a.path("problems")) {
                if (!"fail".equals(p.path("level").asText())) continue;
                for (GenCheckResultDto c : failed) if (c.name().equals(p.path("name").asText())) return false;
            }
            return true;
        }
        return false;
    }
}
