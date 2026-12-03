package com.pair.infra.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/** 서버 JVM 실행(LocalJvmRunner)과 컨테이너 안(run.sh)이 같은 옵션을 쓰는지, 이미지가 버전을 고정하는지 본다 */
class SandboxOptionsParityTest {

    private static final Path SANDBOX_DIR = Path.of("docker", "sandbox");

    private static List<String> lines(String file) throws IOException {
        return Files.readAllLines(SANDBOX_DIR.resolve(file));
    }

    @Test
    void runShJavaCommandsUseTheSharedJvmOptions() throws IOException {
        List<String> javaLines = lines("run.sh").stream().filter(l -> Pattern.compile("\\bjava -D").matcher(l).find()).toList();
        assertEquals(2, javaLines.size(), "run.sh 의 java 실행 줄(출력 비교형, JUnit)");
        for (String line : javaLines) {
            for (String arg : SandboxOptions.JVM_ARGS) assertTrue(line.contains(arg), arg + " 가 run.sh 에 없습니다: " + line);
        }
    }

    @Test
    void runShJavacCommandsUseTheSharedJavacOptions() throws IOException {
        String joined = String.join(" ", SandboxOptions.JAVAC_ARGS);
        List<String> javacLines = lines("run.sh").stream().filter(l -> l.contains("javac -")).toList();
        assertEquals(2, javacLines.size());
        for (String line : javacLines) assertTrue(line.contains(joined), joined + " 가 run.sh 에 없습니다: " + line);
    }

    @Test
    void dockerfilePinsBaseImageByTagAndDigest() throws IOException {
        String from = lines("Dockerfile").stream().filter(l -> l.startsWith("FROM ")).findFirst().orElseThrow();
        assertTrue(Pattern.matches("FROM eclipse-temurin:\\d+\\.\\d+\\.\\d+\\.?\\d*_\\d+-jdk-[a-z]+@sha256:[0-9a-f]{64}", from), "고정되지 않은 베이스 이미지: " + from);
    }

    @Test
    void dockerfileChecksTheExpectedVersions() throws IOException {
        String dockerfile = String.join("\n", lines("Dockerfile"));
        Map<String, String> expected = RuntimeVersions.expected();
        assertTrue(dockerfile.contains("^Python " + expected.get("python").replace(".", "\\.")), "Python " + expected.get("python"));
        assertTrue(dockerfile.contains("'^" + expected.get("gpp") + "'"), "g++ " + expected.get("gpp"));
        assertTrue(dockerfile.contains("^javac " + expected.get("java") + "\\."), "Java " + expected.get("java"));
        assertTrue(dockerfile.contains("TZ=UTC"));
    }

    @Test
    void parsesVersionLines() {
        Map<String, String> v = RuntimeVersions.parse("java=21.0.13.1\npython=3.12.3\n\ngpp=13.3.0\nnoise\n");
        assertEquals(Map.of("java", "21.0.13.1", "python", "3.12.3", "gpp", "13.3.0"), v);
    }

    @Test
    void comparesByPrefixAtDotBoundary() {
        Map<String, String> expected = Map.of("java", "21", "python", "3.12", "gpp", "13");
        assertTrue(RuntimeVersions.differences("x", Map.of("java", "21.0.13.1", "python", "3.12.3", "gpp", "13.3.0"), expected).isEmpty());
        assertTrue(RuntimeVersions.differences("x", Map.of("java", "21+35", "python", "3.12"), expected).isEmpty());
        List<String> diffs = RuntimeVersions.differences("x", Map.of("java", "17.0.2", "python", "3.14.4", "gpp", "131.0"), expected);
        assertEquals(3, diffs.size());
        assertFalse(RuntimeVersions.differences("x", Map.of("python", "3.120"), expected).isEmpty());
        assertTrue(RuntimeVersions.differences("x", Map.of(), expected).isEmpty(), "알 수 없는 항목은 건너뛴다");
    }

    @Test
    void localJvmRunnerReportsServerJavaVersion() {
        assertEquals(Runtime.version().toString(), new LocalJvmRunner(10, List.of()).versions().get("java"));
    }
}
