package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.pair.domain.grader.repository.PromptVersionStateRepository;
import com.pair.domain.grader.service.GraderService;
import com.pair.domain.task.TestTasks;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;
import com.pair.global.config.PairProperties;
import com.pair.infra.ai.ModelClient;
import com.pair.infra.ai.ModelJudge;

/**
 * 판정 프롬프트 캐시 실측(비용 발생): 레포 샘플 응시(order-deadlock, pricing-plan)를 실제 채점 모델로 채점해
 * 호출마다 입력 토큰, 캐시 읽기, 캐시 쓰기를 모은다. 같은 입력으로 ON(체크 목록 분리) 2회, OFF(예전 구조) 1회.
 * 환경 변수 PAIR_CACHE_MEASURE=1 일 때만 돈다. 키는 application-secret.yml 에서 읽는다(OPENAI_API_KEY, ANTHROPIC_API_KEY).
 * 운영 DB 에는 쓰지 않는다(examtest 의 H2). 채점 결과는 임시 폴더에 쓰고 build/judge-cache-measure.json 에만 남긴다.
 * PAIR_CACHE_MEASURE_SAMPLES: 샘플 응시 ID 를 쉼표로(기본 전부).
 */
@SpringBootTest
@ActiveProfiles("examtest")
@EnabledIfEnvironmentVariable(named = "PAIR_CACHE_MEASURE", matches = "1")
@Tag("slow")
class JudgeCacheMeasureLiveTest {

    @TempDir
    static Path dataDir;
    @TempDir
    static Path graderDir;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws IOException {
        r.add("pair.data-dir", () -> dataDir.toString());
        // 채점 결과가 저장소의 grader/runs 에 쌓이지 않게 샘플과 프롬프트 버전만 임시 폴더로 복사한다
        Path src = Path.of("..", "grader").toAbsolutePath().normalize();
        try (Stream<Path> s = Files.walk(src)) {
            for (Path p : s.filter(f -> !src.relativize(f).startsWith("runs")).toList()) {
                Path to = graderDir.resolve(src.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(to);
                else Files.copy(p, to);
            }
        }
        r.add("pair.grader.dir", () -> graderDir.toString());
        r.add("pair.grader.parallel", () -> "1");
        r.add("spring.ai.openai.api-key", () -> "${OPENAI_API_KEY:}");
        r.add("spring.ai.anthropic.api-key", () -> "${ANTHROPIC_API_KEY:}");
    }

    @MockitoBean JavaMailSender mail;
    @Autowired GraderService grader;
    @Autowired ScoringService scoring;
    @Autowired PromptVersionStateRepository prompts;
    @Autowired TaskRepository taskRecords;
    @Autowired TaskFileRepository taskFiles;
    @Autowired TaskQuestionRepository taskQuestions;
    @Autowired ObjectMapper json;
    @Autowired ModelClient models;
    @Autowired PairProperties props;

    @Test
    @SuppressWarnings("BusyWait")
    void measure() throws Exception {
        TestTasks.seed(taskRecords, taskFiles, taskQuestions);
        String only = System.getenv("PAIR_CACHE_MEASURE_SAMPLES");
        List<String> wanted = only == null || only.isBlank() ? null : List.of(only.split(","));
        List<GraderService.AttemptRef> refs = grader.attempts().stream()
                .filter(a -> GraderService.SAMPLE.equals(a.source()))
                .filter(a -> "order-deadlock".equals(a.taskId()) || "pricing-plan".equals(a.taskId()))
                .filter(a -> wanted == null || wanted.contains(a.id()))
                .map(a -> new GraderService.AttemptRef(a.source(), a.id())).toList();
        assertThat(refs).as("샘플 응시").isNotEmpty();
        String versionId = prompts.activeId();
        Object target = AopTestUtils.getUltimateTargetObject(scoring);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("attempts", refs.stream().map(GraderService.AttemptRef::id).toList());
        // 순서 효과를 줄이려고 세 설정을 번갈아 두 바퀴 돈다: OFF(예전 구조), SPLIT(체크 목록 분리 + 첫 호출 먼저), FULL(SPLIT + Claude 캐시)
        // 설정 = {이름, 체크 목록 분리, 첫 호출 먼저, Claude 캐시}
        String[][] passes = {{"off-1", "false", "false", "false"}, {"split-1", "true", "true", "false"}, {"full-1", "true", "true", "true"},
                {"off-2", "false", "false", "false"}, {"split-2", "true", "true", "false"}, {"full-2", "true", "true", "true"}};
        List<Map<String, Object>> results = new ArrayList<>();
        for (String[] p : passes) {
            ReflectionTestUtils.setField(target, "prefixSplit", Boolean.parseBoolean(p[1]));
            ReflectionTestUtils.setField(target, "firstCallFirst", Boolean.parseBoolean(p[2]));
            ReflectionTestUtils.setField(target, "judges", List.of(
                    new ModelJudge("claude", props.judge().claude(), models, Boolean.parseBoolean(p[3])),
                    new ModelJudge("openai", props.judge().openai(), models)));
            long startedNs = System.nanoTime();
            var meta = grader.start(new GraderService.RunRequest(refs, versionId, 1, 1, "api", 10));
            System.out.println("[cache-measure] " + p[0] + " 시작 " + meta.id() + " 응시 " + refs.size() + "개");
            long deadline = System.currentTimeMillis() + 40 * 60_000L;
            while (System.currentTimeMillis() < deadline && "RUNNING".equals(grader.meta(meta.id()).status())) Thread.sleep(5000);
            var done = grader.meta(meta.id());
            System.out.println("[cache-measure] " + p[0] + " " + done.status() + " 성공 " + done.done() + " 실패 " + done.failed() + " $" + done.actualUsd());
            done.errors().forEach(e -> System.out.println("[cache-measure] 오류 " + e));
            Map<String, Object> pass = new LinkedHashMap<>();
            pass.put("pass", p[0]);
            pass.put("prefixSplit", p[1]);
            pass.put("firstCallFirst", p[2]);
            pass.put("claudeCache", p[3]);
            pass.put("seconds", Math.round((System.nanoTime() - startedNs) / 1e9));
            pass.put("runId", meta.id());
            pass.put("actualUsd", done.actualUsd());
            pass.put("errors", done.errors());
            pass.put("calls", calls(meta.id()));
            results.add(pass);
        }
        out.put("passes", results);
        String text = json.copy().enable(SerializationFeature.INDENT_OUTPUT).writeValueAsString(out);
        Path file = Path.of("build", "judge-cache-measure.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        System.out.println("[cache-measure] 저장 " + file.toAbsolutePath());
    }

    /** 실험 폴더의 결과 파일마다 판정 호출 사용량(judgeCalls)을 모은다. */
    private List<Map<String, Object>> calls(String runId) throws IOException {
        List<Map<String, Object>> list = new ArrayList<>();
        Path dir = graderDir.resolve("runs").resolve(runId).resolve("results");
        if (!Files.isDirectory(dir)) return list;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path f : s.filter(x -> x.toString().endsWith(".json")).sorted().toList()) {
                JsonNode r = json.readTree(f.toFile());
                for (JsonNode c : r.path("judgeCalls")) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("attempt", f.getFileName().toString().split("__")[1]);
                    m.put("judge", c.path("judge").asText());
                    m.put("model", c.path("model").asText());
                    m.put("input", c.path("input").asLong());
                    m.put("output", c.path("output").asLong());
                    m.put("cached", c.path("cached").asLong());
                    m.put("cacheWrite", c.path("cacheWrite").asLong());
                    list.add(m);
                }
            }
        }
        return list;
    }
}
