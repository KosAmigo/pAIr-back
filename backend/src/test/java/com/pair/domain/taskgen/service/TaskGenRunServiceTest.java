package com.pair.domain.taskgen.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.pair.infra.sandbox.CodeRunner;

class TaskGenRunServiceTest {

    /** 동시에 몇 개가 도는지 세는 가짜 실행기 */
    static class Counting implements CodeRunner {
        final AtomicInteger now = new AtomicInteger(), max = new AtomicInteger(), calls = new AtomicInteger();

        @Override
        public RunResult run(Map<String, String> sources) {
            calls.incrementAndGet();
            int n = now.incrementAndGet();
            max.accumulateAndGet(n, Math::max);
            try {
                Thread.sleep(80);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            now.decrementAndGet();
            return new RunResult(true, List.of(), 1, 0, List.of(), List.of(), 80);
        }

        @Override
        public BuildResult build(Map<String, String> sources) {
            return new BuildResult(true, List.of(), List.of(), 1);
        }
    }

    @Test
    void limitsConcurrentRuns() throws Exception {
        Counting fake = new Counting();
        TaskGenRunService svc = new TaskGenRunService(fake, 2);
        CountDownLatch done = new CountDownLatch(6);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 6; i++) pool.submit(() -> {
                svc.runner().run(Map.of());
                done.countDown();
            });
            done.await();
        }
        assertEquals(2, fake.max.get());
        assertEquals(0, svc.waiting());
    }

    @Test
    void pythonAndCppGoToTheSandboxRunnerAndJavaStaysLocal() {
        Counting local = new Counting(), sandbox = new Counting();
        TaskGenRunService svc = new TaskGenRunService(local, sandbox, 2);

        svc.runner().run(Map.of("src/shop/A.java", ""));
        svc.runner().run(Map.of("src/shop/a.py", ""));
        svc.runner().run(Map.of("src/shop/a.cpp", ""));

        assertTrue(svc.multiLanguage());
        assertEquals(1, local.calls.get());
        assertEquals(2, sandbox.calls.get());
        assertFalse(new TaskGenRunService(local, 2).multiLanguage(), "응시용 실행기가 local 이면 Python·C++ 를 실행할 수 없다");
    }

    private static org.springframework.beans.factory.ObjectProvider<CodeRunner> provider(CodeRunner r) {
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<CodeRunner> p = org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        org.mockito.Mockito.when(p.getIfAvailable()).thenReturn(r);
        return p;
    }

    private static final com.pair.global.config.PairProperties PAIR =
            new com.pair.global.config.PairProperties(null, null, null, null, new com.pair.global.config.PairProperties.Run(60), null, null);

    private static com.pair.infra.sandbox.RemoteDockerRunner remote() {
        return new com.pair.infra.sandbox.RemoteDockerRunner(new com.pair.global.config.PairProperties(null, null, null, null,
                new com.pair.global.config.PairProperties.Run(60, null, null, 4, 60, "http://sandbox:8282", "token"), null, null));
    }

    @Test
    void 기본값이면_docker_모드여도_Java_는_서버_하위_JVM_이고_자리도_그대로다() {
        Counting docker = new Counting();
        var cfg = new com.pair.global.config.TaskGenRunProperties(8, null, null);

        TaskGenRunService svc = new TaskGenRunService(cfg, PAIR, provider(docker));
        svc.runner().run(Map.of("src/shop/a.py", ""));

        assertEquals(1, docker.calls.get(), "Python 은 예전처럼 샌드박스로 간다");
        assertTrue(svc.environment().containsKey("testJvm.java"), "Java 는 서버 하위 JVM");
        assertEquals(8, TaskGenRunService.slotsFor(cfg, PAIR, docker));
        assertEquals(8, TaskGenRunService.slotsFor(cfg, PAIR, remote()), "플래그가 꺼져 있으면 remote 도 그대로");
    }

    @Test
    void 플래그를_켜고_remote_모드면_Java_도_샌드박스로_가고_자리는_절반이다() {
        var cfg = new com.pair.global.config.TaskGenRunProperties(8, null, null, true);

        assertEquals(2, TaskGenRunService.slotsFor(cfg, PAIR, remote()), "run.max-concurrent 4 의 절반");
        assertEquals(1, TaskGenRunService.slotsFor(new com.pair.global.config.TaskGenRunProperties(1, null, null, true), PAIR, remote()));
    }

    @Test
    void 플래그를_켜고_docker_모드면_Java_도_샌드박스로_가고_자리는_그대로다() {
        Counting docker = new Counting();
        var cfg = new com.pair.global.config.TaskGenRunProperties(8, null, null, true);

        TaskGenRunService svc = new TaskGenRunService(cfg, PAIR, provider(docker));
        svc.runner().run(Map.of("src/shop/A.java", ""));

        assertEquals(1, docker.calls.get(), "Java 도 샌드박스 실행기로 간다");
        assertFalse(svc.environment().containsKey("testJvm.java"), "서버 JVM 이 아니므로 적지 않는다");
        assertEquals(8, TaskGenRunService.slotsFor(cfg, PAIR, docker), "응시자와 나눌 일이 없어 예전 자리 수");
    }

    @Test
    void local_모드면_서버의_별도_JVM_실행기를_쓰고_Python_C플러스플러스는_못_돌린다() {
        var cfg = new com.pair.global.config.TaskGenRunProperties(3, null, null);
        var appLocal = new com.pair.infra.sandbox.LocalJvmRunner(PAIR);

        TaskGenRunService svc = new TaskGenRunService(cfg, PAIR, provider(appLocal));

        assertFalse(svc.multiLanguage());
        assertEquals(3, TaskGenRunService.slotsFor(cfg, PAIR, appLocal));
        assertTrue(svc.environment().containsKey("testJvm.java"));
    }

    @Test
    void passesResultThrough() {
        var r = new TaskGenRunService(new Counting(), 1).runner().run(Map.of());
        assertTrue(r.allPassed());
    }
}
