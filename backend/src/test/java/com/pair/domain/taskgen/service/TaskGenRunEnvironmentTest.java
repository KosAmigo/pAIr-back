package com.pair.domain.taskgen.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.pair.infra.sandbox.CodeRunner;

/** 생성기가 쓴 실행 환경의 버전이 기록되고, 운영 샌드박스 기준과 다르면 드러나는지 본다 */
class TaskGenRunEnvironmentTest {

    private static CodeRunner fake(Map<String, String> versions) {
        return new CodeRunner() {
            @Override
            public RunResult run(Map<String, String> sources) {
                return new RunResult(true, List.of(), 1, 0, List.of(), List.of(), 1);
            }

            @Override
            public BuildResult build(Map<String, String> sources) {
                return new BuildResult(true, List.of(), List.of(), 1);
            }

            @Override
            public Map<String, String> versions() {
                return versions;
            }
        };
    }

    @Test
    void recordsJvmAndSandboxVersions() {
        TaskGenRunService svc = new TaskGenRunService(fake(Map.of("java", "21.0.13.1+2")),
                fake(Map.of("java", "21.0.13.1", "python", "3.12.3", "gpp", "13.3.0")), 1);
        Map<String, String> env = svc.environment();
        assertEquals("21.0.13.1+2", env.get("testJvm.java"));
        assertEquals("3.12.3", env.get("sandbox.python"));
        assertEquals("13.3.0", env.get("sandbox.gpp"));
        assertNull(env.get("differences"));
        assertEquals(env, svc.runner().versions());
    }

    @Test
    void reportsDifferencesFromProductionVersions() {
        TaskGenRunService svc = new TaskGenRunService(fake(Map.of("java", "17.0.9")),
                fake(Map.of("java", "21.0.13.1", "python", "3.14.4", "gpp", "15.2.0")), 1);
        String diffs = svc.environment().get("differences");
        assertTrue(diffs.contains("생성기 서버 JVM java=17.0.9"), diffs);
        assertTrue(diffs.contains("샌드박스 이미지 python=3.14.4"), diffs);
        assertTrue(diffs.contains("샌드박스 이미지 gpp=15.2.0"), diffs);
        assertFalse(diffs.contains("샌드박스 이미지 java"), diffs);
        svc.warnIfEnvironmentDiffers(); // 경고 로그만 남기고 막지 않는다
    }

    @Test
    void javaOnlyRunnerHasNoSandboxEntries() {
        TaskGenRunService svc = new TaskGenRunService(fake(Map.of("java", "21.0.1")), 1);
        Map<String, String> env = svc.environment();
        assertEquals(Map.of("testJvm.java", "21.0.1"), env);
    }
}
