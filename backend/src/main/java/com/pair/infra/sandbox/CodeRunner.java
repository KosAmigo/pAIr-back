package com.pair.infra.sandbox;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 응시자 코드를 컴파일하고 테스트를 돌리는 방법. 구현은 설정으로 바꿀 수 있다.
 * 구현은 서버의 별도 JVM 에서 도는 {@link LocalJvmRunner}(기본), Docker 컨테이너에서 도는 {@link SandboxRunner},
 * 별도 샌드박스 서버에 맡기는 {@link RemoteDockerRunner} 셋이고 {@code pair.run.mode} 로 고른다.
 * 응시 서비스와 채점은 이 인터페이스만 알고, 코드가 어디서 도는지는 모른다.
 */
public interface CodeRunner {

    /** exitCode: 출력 비교형 사례의 프로그램 종료 코드(124 는 시간 초과), stderr: 그 사례의 표준 오류. 테스트형이거나 모르면 null */
    record TestCase(String name, boolean passed, String message, Integer exitCode, String stderr) {
        public TestCase(String name, boolean passed, String message) {
            this(name, passed, message, null, null);
        }
    }

    /** 컴파일 오류/경고 한 건. file 은 응시 작업 폴더 기준 상대 경로. */
    record CompileDiagnostic(String file, long line, long column, String severity, String message) {}

    record BuildResult(boolean compiled, List<String> lines, List<CompileDiagnostic> diagnostics, long millis) {}

    record RunResult(boolean compiled, List<String> lines, int passed, int failed,
                     List<TestCase> tests, List<CompileDiagnostic> diagnostics, long millis) {
        public boolean allPassed() {
            return compiled && failed == 0 && passed > 0;
        }
    }

    /**
     * 컴파일한 뒤 테스트를 돌린다.
     *
     * @param sources 한 언어의 소스 파일들 (상대 경로 → 내용). Python·C++ 은 docker/remote 실행에서만 된다
     */
    RunResult run(Map<String, String> sources);

    BuildResult build(Map<String, String> sources);

    /**
     * 입력 중인 코드의 컴파일 검사. {@link #build} 와 같되, 실행 자리가 바로 비어 있지 않으면 기다리지 않고
     * {@link SandboxRunner.BusyException} 을 던져 응시자의 빌드·실행 버튼을 늦추지 않는다. 컨테이너를 쓰지 않는 실행기는 build 를 그대로 쓴다.
     */
    default BuildResult check(Map<String, String> sources) {
        return build(sources);
    }

    /** 이 실행기가 코드를 돌리는 환경의 언어 버전(java, python, gpp ...). 알 수 없으면 빈 맵 */
    default Map<String, String> versions() {
        return Map.of();
    }

    static Map<String, Object> summary(RunResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("compiled", r.compiled());
        m.put("passed", r.passed());
        m.put("failed", r.failed());
        m.put("millis", r.millis());
        return m;
    }
}
