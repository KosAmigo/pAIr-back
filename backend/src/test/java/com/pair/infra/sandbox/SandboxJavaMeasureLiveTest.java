package com.pair.infra.sandbox;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.global.config.PairProperties;

/**
 * 생성기의 Java 실행 경로 비교: 서버 하위 JVM(LocalJvmRunner, sandbox-java=false)과 Docker 샌드박스(SandboxRunner, sandbox-java=true)가
 * 같은 과제 코드를 돌렸을 때 통과 여부가 같은지, 한 번 걸리는 시간이 얼마나 다른지 잰다.
 * 출력 비교형 과제는 어느 설정이든 샌드박스로 가고 LocalJvmRunner 는 거절하므로(TaskGenRunService.run), 두 설정이 갈리는 JUnit 경로를 쓴다:
 * 과제마다 정답 코드와 입력 사례를 가져와, 사례마다 Main 을 자식 JVM 으로 돌려 기대 출력과 비교하는 JUnit 테스트(CasesTest)를 붙인다.
 * 과제 코드는 RDS 를 직접 읽지 않고 로컬 내보내기 폴더(PAIR_MEASURE_EXPORT_DIR, 예: pilot-data/rds-export-1209 의 tasks.jsonl, task_files.jsonl)에서 읽는다.
 * 비용은 0 이다(AI 호출 없음). Docker 와 pair-sandbox 이미지가 있어야 한다(sh docker/sandbox/build.sh).
 * 결과 표는 PAIR_MEASURE_OUT 파일(없으면 표준 출력)에 쓴다.
 */
@Tag("slow")
@EnabledIfEnvironmentVariable(named = "PAIR_MEASURE_EXPORT_DIR", matches = ".+")
class SandboxJavaMeasureLiveTest {

    private static final int TASKS = Integer.parseInt(System.getenv().getOrDefault("PAIR_MEASURE_TASKS", "8"));
    private static final int REPEATS = 3;

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void localJvmAndSandboxGiveTheSameResult() throws Exception {
        Path dir = Path.of(System.getenv("PAIR_MEASURE_EXPORT_DIR"));
        Map<Long, String> codes = new LinkedHashMap<>();
        for (JsonNode t : lines(dir.resolve("tasks.jsonl"))) {
            if ("DEV".equals(t.path("track").asText())) codes.put(t.path("task_id").asLong(), t.path("code").asText());
        }
        Map<Long, Map<String, String>> files = new TreeMap<>();
        for (JsonNode f : lines(dir.resolve("task_files.jsonl"))) {
            long id = f.path("task_id").asLong();
            if (codes.containsKey(id) && f.hasNonNull("content")) files.computeIfAbsent(id, k -> new TreeMap<>()).put(f.path("path").asText(), f.path("content").asText());
        }

        PairProperties props = new PairProperties(null, null, null, null, new PairProperties.Run(60), null, null);
        CodeRunner local = new LocalJvmRunner(60, List.of("-Xmx256m"));
        CodeRunner box = new SandboxRunner(props);

        StringBuilder out = new StringBuilder("| 과제 | 케이스 | 서버 JVM 통과 | 샌드박스 통과 | 결과 같음 | 서버 JVM ms(첫 번째, 이후 평균) | 샌드박스 ms(첫 번째, 이후 평균) |\n|---|---:|---:|---:|---|---:|---:|\n");
        int done = 0;
        for (var e : files.entrySet()) {
            if (done >= TASKS) break;
            Map<String, String> all = e.getValue();
            if (!all.containsKey("src/Main.java") || all.keySet().stream().noneMatch(OutputCases::isInput)) continue;
            Map<String, String> sources = solutionSources(all);
            sources.put("src/CasesTest.java", casesTest(all));
            int cases = (int) all.keySet().stream().filter(p -> p.startsWith("cases/") && p.endsWith(".out")).count();

            Run a = measure(local, sources);
            Run b = measure(box, sources);
            boolean same = a.compiled == b.compiled && a.passed == b.passed && a.failed == b.failed;
            out.append("| ").append(codes.get(e.getKey())).append(" | ").append(cases)
                    .append(" | ").append(a.passed).append("/").append(a.passed + a.failed).append(" | ").append(b.passed).append("/").append(b.passed + b.failed)
                    .append(" | ").append(same ? "같음" : "다름").append(" | ").append(a.timing()).append(" | ").append(b.timing()).append(" |\n");
            done++;
        }
        String table = out.toString();
        String target = System.getenv("PAIR_MEASURE_OUT");
        if (target == null || target.isBlank()) System.out.println(table);
        else Files.writeString(Path.of(target), table, StandardCharsets.UTF_8);
    }

    /** 시작 코드에 정답 파일(_gen/solution/ 아래 .txt)을 덮어쓴 코드 + Main (사례 입력과 기대 출력은 CasesTest 안에 넣는다) */
    private static Map<String, String> solutionSources(Map<String, String> all) {
        Map<String, String> s = new TreeMap<>();
        all.forEach((p, c) -> {
            if (p.startsWith("src/")) s.put(p, c);
        });
        all.forEach((p, c) -> {
            String prefix = "_gen/solution/";
            if (p.startsWith(prefix) && p.endsWith(".txt")) s.put(p.substring(prefix.length(), p.length() - ".txt".length()), c);
        });
        return s;
    }

    /** 사례마다 Main 을 자식 JVM 으로 돌려 표준 출력을 기대 출력과 비교하는 JUnit 5 테스트 */
    private static String casesTest(Map<String, String> all) {
        StringBuilder t = new StringBuilder("""
                import static org.junit.jupiter.api.Assertions.assertEquals;

                import java.io.File;
                import java.nio.charset.StandardCharsets;
                import org.junit.jupiter.api.Test;

                class CasesTest {
                    static String run(String input) throws Exception {
                        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
                        String classes = new File(CasesTest.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
                        ProcessBuilder pb = new ProcessBuilder(java, "-cp", classes, "Main");
                        pb.redirectErrorStream(true);
                        Process p = pb.start();
                        p.getOutputStream().write(input.getBytes(StandardCharsets.UTF_8));
                        p.getOutputStream().close();
                        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                        p.waitFor();
                        return out.strip();
                    }
                """);
        int n = 0;
        for (var e : all.entrySet()) {
            String p = e.getKey();
            if (!(p.startsWith("cases/") && p.endsWith(".out"))) continue;
            String in = all.get(p.substring(0, p.length() - ".out".length()) + ".in");
            if (in == null) continue;
            t.append("    @Test void case").append(n++).append("() throws Exception { assertEquals(")
                    .append(lit(e.getValue().strip())).append(", run(").append(lit(in)).append(")); }\n");
        }
        return t.append("}\n").toString();
    }

    private static String lit(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '\\' -> b.append("\\\\");
                case '"' -> b.append("\\\"");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> b.append(c);
            }
        }
        return b.append('"').toString();
    }

    private record Run(boolean compiled, int passed, int failed, List<Long> millis) {
        String timing() {
            long first = millis.getFirst();
            double rest = millis.stream().skip(1).mapToLong(Long::longValue).average().orElse(first);
            return first + ", " + Math.round(rest);
        }
    }

    private static Run measure(CodeRunner runner, Map<String, String> sources) {
        List<Long> millis = new ArrayList<>();
        CodeRunner.RunResult r = null;
        for (int i = 0; i < REPEATS; i++) {
            long t = System.nanoTime();
            r = runner.run(sources);
            millis.add((System.nanoTime() - t) / 1_000_000);
        }
        if (r.failed() > 0 || !r.compiled()) {
            String why = r.tests().stream().filter(tc -> !tc.passed()).findFirst().map(tc -> String.valueOf(tc.message())).orElse(String.join(" / ", r.lines()));
            why = why.replace('\n', '|');
            System.out.println("[measure] 실패 이유: " + (why.length() > 900 ? why.substring(0, 900) : why));
        }
        return new Run(r.compiled(), r.passed(), r.failed(), millis);
    }

    private List<JsonNode> lines(Path file) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) out.add(json.readTree(line));
        }
        return out;
    }
}
