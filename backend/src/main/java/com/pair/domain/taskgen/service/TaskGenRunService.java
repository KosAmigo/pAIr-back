package com.pair.domain.taskgen.service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import com.pair.global.config.PairProperties;
import com.pair.global.config.TaskGenRunProperties;
import com.pair.infra.sandbox.CodeRunner;
import com.pair.infra.sandbox.OutputCases;
import com.pair.infra.sandbox.RuntimeVersions;
import com.pair.infra.sandbox.LocalJvmRunner;
import com.pair.infra.sandbox.RemoteDockerRunner;
import com.pair.infra.sandbox.SourceLanguage;

/**
 * 과제 생성기 전용 코드 실행 장치.
 * 응시용 CodeRunner(pair.run.mode)와 따로 있어서, 생성기가 아무리 바빠도 응시자 실행을 막지 않는다.
 */
@Service
@Slf4j
public class TaskGenRunService {

    private final CodeRunner delegate;
    /** Python·C++ 를 돌릴 수 있는 응시용 실행기(pair.run.mode=docker·remote). local 이면 null */
    private final CodeRunner sandbox;
    private final Semaphore slots;

    /**
     * 기본은 Java 를 서버의 별도 JVM 에서 돌린다(환경 변수는 비워서). pair.taskgen.run.sandbox-java=true 이고 응시용 실행기가 docker·remote 면
     * Java 도 같은 샌드박스로 보낸다(격리). 그중 remote 만 응시자와 샌드박스 서버를 나눠 쓰므로, 생성기 자리를
     * 샌드박스 동시 상한(pair.run.max-concurrent)의 절반(최소 1)과 생성기 설정 중 작은 값으로 줄인다. docker 는 예전 자리 수 그대로.
     */
    @org.springframework.beans.factory.annotation.Autowired
    public TaskGenRunService(TaskGenRunProperties cfg, PairProperties pair, ObjectProvider<CodeRunner> appRunner) {
        this(appRunner.getIfAvailable(), cfg, pair);
    }

    private TaskGenRunService(CodeRunner app, TaskGenRunProperties cfg, PairProperties pair) {
        this(runnerFor(cfg, pair, sandboxOrNull(app)), sandboxOrNull(app), slotsFor(cfg, pair, app));
    }

    private static CodeRunner runnerFor(TaskGenRunProperties cfg, PairProperties pair, CodeRunner sandbox) {
        return sandbox != null && cfg.sandboxJava() ? sandbox
                : new LocalJvmRunner(cfg.timeoutOr(pair.run().timeoutSeconds()), List.of("-Xmx" + cfg.heapMb() + "m"));
    }

    static int slotsFor(TaskGenRunProperties cfg, PairProperties pair, CodeRunner app) {
        boolean sharedRemote = cfg.sandboxJava() && app instanceof RemoteDockerRunner;
        return sharedRemote ? Math.min(cfg.maxConcurrent(), Math.max(1, pair.run().maxConcurrent() / 2)) : cfg.maxConcurrent();
    }

    /** 테스트용: 실행기와 동시 실행 수를 직접 넘긴다(Java 만) */
    TaskGenRunService(CodeRunner delegate, int maxConcurrent) {
        this(delegate, null, maxConcurrent);
    }

    /** 테스트용: Java 실행기와 Python·C++ 실행기를 따로 넘긴다 */
    TaskGenRunService(CodeRunner delegate, CodeRunner sandbox, int maxConcurrent) {
        this.delegate = delegate;
        this.sandbox = sandbox;
        this.slots = new Semaphore(maxConcurrent, true);
    }

    private static CodeRunner sandboxOrNull(CodeRunner appRunner) {
        return appRunner == null || appRunner instanceof LocalJvmRunner ? null : appRunner;
    }

    /** Python·C++ 를 실행할 수 있는가(실행기가 docker·remote 일 때만) */
    public boolean multiLanguage() {
        return sandbox != null;
    }

    /**
     * 생성기가 코드를 돌리는 환경의 언어 버전: Java 테스트는 이 서버 JVM(testJvm.java), Python·C++ 는 응시용 실행기의 이미지(sandbox.*).
     * 기대 버전(운영 샌드박스 이미지 기준)과 다른 항목이 있으면 differences 에 적는다. report.json 의 environment 로 남는다.
     */
    public Map<String, String> environment() {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        // 샌드박스가 Java 도 돌리면 서버 JVM 이 아니므로 testJvm 은 적지 않는다
        Map<String, String> jvm = delegate == sandbox ? Map.of() : delegate.versions();
        jvm.forEach((k, v) -> m.put("testJvm." + k, v));
        Map<String, String> box = sandbox == null ? Map.of() : sandbox.versions();
        box.forEach((k, v) -> m.put("sandbox." + k, v));
        List<String> diffs = new java.util.ArrayList<>();
        Map<String, String> expected = RuntimeVersions.expected();
        diffs.addAll(RuntimeVersions.differences("생성기 서버 JVM", jvm, expected));
        diffs.addAll(RuntimeVersions.differences("샌드박스 이미지", box, expected));
        if (!diffs.isEmpty()) m.put("differences", String.join("; ", diffs));
        return m;
    }

    /** 생성을 시작할 때 부른다: 실행 환경이 운영 샌드박스 기준 버전과 다르면 경고 로그를 남긴다(생성은 막지 않는다) */
    public void warnIfEnvironmentDiffers() {
        String diffs = environment().get("differences");
        if (diffs != null) {
            log.warn("과제 생성기의 실행 환경이 운영 샌드박스와 다릅니다. 통과한 과제가 운영 응시에서 다르게 동작할 수 있습니다: {}", diffs);
        }
    }

    /** 컴파일하고 테스트를 돌린다. 자리가 날 때까지 줄을 선다 */
    public CodeRunner.RunResult run(Map<String, String> sources) {
        long queued = System.nanoTime();
        slots.acquireUninterruptibly();
        long start = System.nanoTime();
        try {
            // Python·C++ 과 출력 비교형(cases/*.in, Main 실행)은 서버 JVM 실행기가 못 돌려 응시용 실행기(docker·remote)로 보낸다
            boolean other = sandbox != null && (SourceLanguage.of(sources.keySet()) != SourceLanguage.JAVA || OutputCases.isOutputTask(sources.keySet()));
            return (other ? sandbox : delegate).run(sources);
        } finally {
            slots.release();
            TaskGeneratorService.recordRun(TimeUnit.NANOSECONDS.toMillis(start - queued), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        }
    }

    /** 생성기 서비스들이 기존 CodeRunner 모양으로 받아 쓰는 보기. 스프링 빈이 아니다 */
    public CodeRunner runner() {
        return new CodeRunner() {
            @Override
            public RunResult run(Map<String, String> sources) {
                return TaskGenRunService.this.run(sources);
            }

            @Override
            public BuildResult build(Map<String, String> sources) {
                return delegate.build(sources);
            }

            @Override
            public Map<String, String> versions() {
                return environment();
            }
        };
    }

    /** 지금 줄을 서서 기다리는 실행 수(확인용) */
    public int waiting() {
        return slots.getQueueLength();
    }
}
