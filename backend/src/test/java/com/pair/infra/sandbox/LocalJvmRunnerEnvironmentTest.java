package com.pair.infra.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.pair.global.config.PairProperties;

/** 하위 JVM 이 부모(앱 서버)의 환경 변수, 특히 비밀을 물려받지 않는지와 운영에서 local 실행을 거부하는지 */
class LocalJvmRunnerEnvironmentTest {

    @Test
    void 허용_목록_밖의_환경_변수는_하위_프로세스에_주지_않는다() {
        Map<String, String> parent = Map.of(
                "PATH", "/usr/bin", "JAVA_HOME", "/jdk",
                "PAIR_DB_PASSWORD", "fake-db-secret", "ANTHROPIC_API_KEY", "fake-key", "PAIR_AUTH_JWT_SECRET", "fake-jwt");

        Map<String, String> env = LocalJvmRunner.minimalEnvironment(parent, Path.of("work"));

        assertThat(env).containsEntry("PATH", "/usr/bin").containsEntry("JAVA_HOME", "/jdk");
        assertThat(env.keySet()).doesNotContain("PAIR_DB_PASSWORD", "ANTHROPIC_API_KEY", "PAIR_AUTH_JWT_SECRET");
        assertThat(env.values()).noneMatch(v -> v.startsWith("fake-"));
        assertThat(env.get("TMPDIR")).isEqualTo(Path.of("work").toString());
    }

    @Test
    void 운영에서는_local_실행을_거부한다() {
        assertThatThrownBy(() -> LocalJvmRunner.requireNotProduction("prod")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pair.run.mode=local");
        LocalJvmRunner.requireNotProduction("local-PC");
    }

    @Test
    @Tag("slow")
    void 실제_하위_JVM_이_부모_환경_변수를_못_본다() {
        // 부모 JVM 에는 PATH 외에도 OS 가 준 변수가 여럿 있다. 하위 JVM 의 테스트가 허용 밖 이름을 하나라도 보면 실패한다
        String test = "package envcheck;\nimport static org.junit.jupiter.api.Assertions.assertTrue;\nimport org.junit.jupiter.api.Test;\n"
                + "class EnvTest {\n"
                + "  @Test void onlyAllowed() {\n"
                + "    java.util.Set<String> ok = java.util.Set.of(\"PATH\",\"JAVA_HOME\",\"SystemRoot\",\"SYSTEMROOT\",\"windir\",\"COMSPEC\",\"LANG\",\"LC_ALL\",\"TMPDIR\",\"TEMP\",\"TMP\",\"HOME\");\n"
                + "    for (String k : System.getenv().keySet()) assertTrue(k.startsWith(\"=\") || ok.stream().anyMatch(k::equalsIgnoreCase), \"허용 밖 환경 변수: \" + k);\n"
                + "  }\n}\n";
        var runner = new LocalJvmRunner(new PairProperties(null, null, null, null, new PairProperties.Run(60), null, null));

        CodeRunner.RunResult r = runner.run(Map.of("test/envcheck/EnvTest.java", test));

        assertThat(r.allPassed()).as(String.join("\n", r.lines())).isTrue();
    }
}
