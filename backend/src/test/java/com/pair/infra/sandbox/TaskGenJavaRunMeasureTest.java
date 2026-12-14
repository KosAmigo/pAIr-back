package com.pair.infra.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.pair.domain.task.TestTasks;
import com.pair.global.config.PairProperties;

/**
 * 과제 생성기의 Java 테스트 실행을 서버 하위 JVM(LocalJvmRunner)과 도커 샌드박스(SandboxRunner)로 각각 돌려 시간을 잰다.
 * 실제 과제 자료(order-deadlock: 정답 + 공개 테스트 + 숨은 테스트 5개)를 쓰고 AI 는 부르지 않는다.
 * 실행: PAIR_SANDBOX_MEASURE=1 (Docker 와 pair-sandbox 이미지 필요). 결과는 표준 출력의 JAVA-RUN-MEASURE 줄.
 */
@Tag("slow")
@EnabledIfEnvironmentVariable(named = "PAIR_SANDBOX_MEASURE", matches = "1")
class TaskGenJavaRunMeasureTest {

    private static final int REPEAT = 6;
    private static final int[] CONCURRENCY = {1, 2, 4, 8};
    private static final int RUNS_PER_LEVEL = 16;

    private static Map<String, String> task() throws Exception {
        Map<String, String> files = new HashMap<>(TestTasks.fixtureFiles("order-deadlock", "files"));
        try (InputStream in = TaskGenJavaRunMeasureTest.class.getResourceAsStream("/solutions/order-deadlock/OrderService.java")) {
            files.put("src/shop/OrderService.java", new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8));
        }
        Map<String, String> all = new HashMap<>();
        files.forEach((k, v) -> {
            if (k.startsWith("src/") || k.startsWith("test/")) all.put(k, v);
        });
        TestTasks.fixtureFiles("order-deadlock", "hidden").forEach((k, v) -> all.put("hidden/" + k, v));
        return all;
    }

    private static long timed(CodeRunner runner, Map<String, String> sources) {
        long t = System.nanoTime();
        CodeRunner.RunResult r = runner.run(sources);
        assertThat(r.compiled()).isTrue();
        assertThat(r.failed()).as(String.join("\n", r.lines())).isZero();
        return (System.nanoTime() - t) / 1_000_000;
    }

    private static String measure(String name, CodeRunner runner, Map<String, String> sources) throws Exception {
        StringBuilder out = new StringBuilder();
        long first = timed(runner, sources);
        List<Long> warm = new ArrayList<>();
        for (int i = 0; i < REPEAT; i++) warm.add(timed(runner, sources));
        out.append("JAVA-RUN-MEASURE ").append(name).append(" first=").append(first).append("ms warm(avg/min/max)=")
                .append((long) warm.stream().mapToLong(Long::longValue).average().orElse(0)).append('/')
                .append(warm.stream().mapToLong(Long::longValue).min().orElse(0)).append('/')
                .append(warm.stream().mapToLong(Long::longValue).max().orElse(0)).append("ms\n");
        for (int c : CONCURRENCY) {
            long start = System.nanoTime();
            try (ExecutorService pool = Executors.newFixedThreadPool(c)) {
                List<Future<Long>> fs = new ArrayList<>();
                for (int i = 0; i < RUNS_PER_LEVEL; i++) fs.add(pool.submit(() -> timed(runner, sources)));
                long sum = 0, max = 0;
                for (Future<Long> f : fs) {
                    long v = f.get();
                    sum += v;
                    max = Math.max(max, v);
                }
                double sec = (System.nanoTime() - start) / 1e9;
                out.append("JAVA-RUN-MEASURE ").append(name).append(" concurrency=").append(c).append(" runs=").append(RUNS_PER_LEVEL)
                        .append(" total=").append(String.format("%.1f", sec)).append("s throughput=")
                        .append(String.format("%.2f", RUNS_PER_LEVEL / sec)).append("/s avgEach=").append(sum / RUNS_PER_LEVEL)
                        .append("ms maxEach=").append(max).append("ms\n");
            }
        }
        return out.toString();
    }

    @Test
    void 하위_JVM_과_도커_샌드박스의_Java_테스트_실행_시간() throws Exception {
        Map<String, String> sources = task();
        // 생성기 기본 설정(TaskGenRunService): 제한 시간 응시용과 같음, 힙 256MB
        CodeRunner local = new LocalJvmRunner(60, List.of("-Xmx256m"));
        // 동시 상한을 크게 열어 두고(8) 병목이 컨테이너 자체인지 본다. 응시용 기본은 4
        CodeRunner docker = new SandboxRunner(new PairProperties(null, null, null, null,
                new PairProperties.Run(60, "docker", "pair-sandbox", 8, 120, null, null), null, null));
        String report = measure("local-jvm", local, sources) + measure("docker-sandbox", docker, sources);
        System.out.println(report);
        assertThat(report).contains("docker-sandbox");
    }
}
