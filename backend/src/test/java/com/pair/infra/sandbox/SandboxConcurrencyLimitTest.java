package com.pair.infra.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.Metrics;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import com.pair.global.config.PairProperties;

/** 동시 실행 상한과 대기열: 상한을 넘기지 않고, 줄이 너무 길면 거절한다. */
@Tag("slow") // 실제 Docker 컨테이너를 여러 개 띄워 수십 초 걸린다
@EnabledIf("com.pair.infra.sandbox.SandboxRunnerTest#dockerReady")
class SandboxConcurrencyLimitTest {

    /** 병렬로 도는 다른 Docker 테스트(SandboxRunnerTest 등)의 pair-run-* 컨테이너를 세지 않게 이 테스트만의 이름을 쓴다 */
    private static final String PREFIX = "pair-limit-test-";

    private static SandboxRunner runner(int max, int queueWait) {
        return new SandboxRunner(new PairProperties(null, null, null, null,
                new PairProperties.Run(30, null, null, max, queueWait), null, null), PREFIX);
    }

    private static int runningContainers() throws Exception {
        Process p = new ProcessBuilder("docker", "ps", "-q", "--filter", "name=" + PREFIX).start();
        String out = new String(p.getInputStream().readAllBytes()).trim();
        p.waitFor();
        return out.isEmpty() ? 0 : out.split("\\s+").length;
    }

    private static final Map<String, String> OK = Map.of("src/a/A.java", "package a; public class A {}");

    @Test
    @SuppressWarnings("BusyWait")
    void neverRunsMoreContainersThanTheLimit_andAllRequestsFinish() throws Exception {
        SandboxRunner runner = runner(2, 120);
        AtomicInteger peak = new AtomicInteger();
        AtomicBoolean done = new AtomicBoolean();
        Thread watcher = Thread.ofVirtual().start(() -> {
            try {
                while (!done.get()) {
                    peak.accumulateAndGet(runningContainers(), Math::max);
                    Thread.sleep(100);
                }
            } catch (Exception ignored) { }
        });
        List<CodeRunner.BuildResult> results = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<CodeRunner.BuildResult>> fs = new ArrayList<>();
            for (int i = 0; i < 6; i++) fs.add(pool.submit(() -> runner.build(OK)));
            for (var f : fs) results.add(f.get());
        }
        done.set(true);
        watcher.join();
        assertEquals(6, results.stream().filter(CodeRunner.BuildResult::compiled).count());
        assertTrue(peak.get() >= 1 && peak.get() <= 2, "동시에 떠 있던 컨테이너 최대 " + peak.get());
    }

    /** 6초 걸리는 테스트: 실행 자리를 오래 잡아 두는 용도 */
    private static final Map<String, String> SLOW = Map.of("src/s/SlowTest.java", """
            package s;
            import org.junit.jupiter.api.Test;
            class SlowTest { @Test void t() throws Exception { Thread.sleep(6000); } }
            """);

    @Test
    void checkGivesUpAtOnceWhenNoSlotIsFree_withoutCountingAsRejection() throws Exception {
        SandboxRunner runner = runner(1, 60);
        double rejectedBefore = Metrics.counter("pair_sandbox_busy_total").count();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<CodeRunner.RunResult> first = pool.submit(() -> runner.run(SLOW));
            Thread.sleep(2000); // 첫 요청이 자리를 잡을 때까지
            long started = System.nanoTime();
            assertThrows(SandboxRunner.BusyException.class, () -> runner.check(OK));
            assertTrue(System.nanoTime() - started < 1_000_000_000L, "입력 중 검사는 줄 서지 않고 바로 포기해야 한다");
            assertEquals(rejectedBefore, Metrics.counter("pair_sandbox_busy_total").count(), "SandboxRejecting 경보 지표를 올리면 안 된다");
            assertEquals(1, first.get().passed(), "자리를 잡은 요청은 영향받지 않아야 한다");
        }
        // 자리가 비면 build 와 같은 결과를 낸다
        assertTrue(runner.check(OK).compiled());
    }

    @Test
    void rejectsWhenQueueWaitIsExceeded() throws Exception {
        SandboxRunner runner = runner(1, 1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<CodeRunner.RunResult> first = pool.submit(() -> runner.run(SLOW));
            Thread.sleep(2000); // 첫 요청이 자리를 잡을 때까지
            assertThrows(SandboxRunner.BusyException.class, () -> runner.build(OK));
            assertEquals(1, first.get().passed(), "자리를 잡은 요청은 영향받지 않아야 한다");
        }
        assertEquals(0, runningContainers());
        // 자리가 반납됐으니 다시 실행된다
        assertTrue(runner.build(OK).compiled());
    }
}
