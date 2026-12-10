package com.pair.infra.sandbox;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.pair.global.config.PairProperties;

/**
 * 응시자 코드를 일회용 Docker 컨테이너 안에서 컴파일·실행한다 (실행 1회 = 컨테이너 1개).
 * 인터넷 차단, 메모리 512MB, CPU 1개, 프로세스 128개, 루트 읽기 전용, 일반 사용자, 권한 제거.
 * 설정 {@code pair.run.mode=docker} 일 때 쓴다. 이미지는 {@code docker/sandbox/build.sh} 로 만든다.
 * <p>
 * 한계: 테스트 결과(JUnit XML)는 응시자 코드와 같은 컨테이너에서 나온다. 표식에 실행마다 다른 난수를 써서 흉내내기를
 * 어렵게 했지만, 채점을 완전히 믿으려면 숨은 테스트는 응시자 코드와 다른 컨테이너에서 돌려야 한다.
 */
@Component
@ConditionalOnProperty(prefix = "pair.run", name = "mode", havingValue = "docker")
@Slf4j
@SuppressWarnings("java:S5443") // createTempDirectory 는 소유자만 접근하는 폴더(0700)를 만든다
public class SandboxRunner implements CodeRunner {

    /** 컨테이너 시작·컴파일에 드는 시간. 테스트 제한시간({@code timeoutSeconds})과 별도로 더 기다려 준다. */
    private static final int STARTUP_GRACE_SECONDS = 15;
    /** 컨테이너 안에서 거는 제한을 서버 제한보다 늦추는 시간(초) */
    private static final int CONTAINER_DEADLINE_MARGIN_SECONDS = 5;
    /** 실행 컨테이너 이름 앞부분. 남은 컨테이너를 찾을 때 쓴다 */
    static final String CONTAINER_PREFIX = "pair-run-";
    private static final int MAX_LINES = 400;
    private static final int MAX_REPORT_CHARS = 2_000_000;
    /** run.sh 가 사례의 표준 오류 앞에 붙이는 머리 줄 */
    private static final Pattern STDERR_HEADER = Pattern.compile("^── .+ \\(표준 오류\\)$");
    private static final int MAX_STDERR_CHARS = 8000;
    private static final Pattern DIAGNOSTIC = Pattern.compile("^/workspace/src/(.+?\\.(?:java|py|cpp|h|hpp)):(\\d+):(?:(\\d+):)? (?:fatal )?(error|warning): (.*)$");

    private final int timeoutSeconds;
    private final String dockerBin;
    private final String image;
    /** 동시 실행 상한. 공정(fair)이라 먼저 온 순서대로 자리가 난다. */
    private final Semaphore slots;
    /** 실행 중인 요청 수 (지표용). Prometheus 가 읽는 값이라 자리 대기 중인 요청은 포함하지 않는다. */
    private final AtomicInteger running = new AtomicInteger();
    private final int queueWaitSeconds;
    private final String containerPrefix;
    private volatile Map<String, String> imageVersions;

    @Autowired
    public SandboxRunner(PairProperties props) {
        this(props, CONTAINER_PREFIX);
    }

    /** 테스트용: 컨테이너 이름 앞부분을 바꿔, 병렬로 도는 다른 테스트의 컨테이너를 세거나 지우지 않게 한다 */
    SandboxRunner(PairProperties props, String containerPrefix) {
        this.containerPrefix = containerPrefix;
        this.timeoutSeconds = props.run().timeoutSeconds();
        this.dockerBin = props.run().dockerBin();
        this.image = props.run().dockerImage();
        this.slots = new Semaphore(props.run().maxConcurrent(), true);
        this.queueWaitSeconds = props.run().queueWaitSeconds();
        Gauge.builder("pair_sandbox_running", running, AtomicInteger::get)
                .description("지금 컨테이너에서 실행 중인 요청 수")
                .register(Metrics.globalRegistry);
    }

    /** 실행 대기열이 너무 길어 자리를 못 얻었다. 잠시 뒤 다시 시도하면 된다. */
    public static class BusyException extends RuntimeException {
        BusyException(String message) {
            super(message);
        }
    }

    @Override
    public RunResult run(Map<String, String> sources) {
        Exec e = exec("run", sources, queueWaitSeconds);
        List<String> lines = new ArrayList<>(e.compileLines.stream().map(SandboxRunner::hidePaths).toList());
        List<CompileDiagnostic> diags = diagnosticsOf(e.compileLines);
        if (!e.compiled) {
            lines.add("[ERROR] 컴파일에 실패했습니다.");
            return new RunResult(false, lines, 0, 0, List.of(), diags, e.millis);
        }
        lines.addAll(e.runLines);
        List<TestCase> tests = new ArrayList<>(e.cases); // 출력 비교형: 사례별 출력(비교는 OutputCases)
        e.reports.forEach(xml -> tests.addAll(JunitReports.parseXml(xml)));
        int passed = (int) tests.stream().filter(TestCase::passed).count();
        int failed = tests.size() - passed;
        if (e.timedOut) {
            lines.add("[TIMEOUT] 실행 제한 시간 " + timeoutSeconds + "초(컨테이너 준비 시간 별도)를 넘겨 실행을 중단했습니다. 교착 상태일 수 있습니다.");
            failed = Math.max(1, failed);
        } else if (tests.isEmpty() && (e.exitCode != 0 || e.junitExit == null || e.junitExit != 0)) {
            // 리포트 없이 끝남: 테스트 실행기가 죽었다 (메모리 초과, 디스크 가득 참 등)
            lines.add("[ERROR] 테스트 실행이 비정상 종료했습니다 (exit " + (e.junitExit != null ? e.junitExit : e.exitCode) + "). 잘못된 메모리 접근, 메모리 초과, 저장공간 초과일 수 있습니다.");
            failed = 1;
        }
        return new RunResult(true, lines, passed, failed, tests, diags, e.millis);
    }

    /** 이미지에 든 언어 버전(/opt/versions.sh). 이미지는 서버가 도는 동안 바뀌지 않으므로 한 번 읽으면 기억한다. 못 읽으면 빈 맵 */
    @Override
    public Map<String, String> versions() {
        Map<String, String> known = imageVersions;
        if (known != null) return known;
        try {
            Process p = new ProcessBuilder(dockerBin, "run", "--rm", "--network", "none", "--entrypoint", "/opt/versions.sh", image)
                    .redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) {
                p.destroyForcibly();
                log.warn("샌드박스 이미지({})의 언어 버전을 읽지 못했습니다: {}", image, out.strip());
                return Map.of();
            }
            imageVersions = Map.copyOf(RuntimeVersions.parse(out));
            return imageVersions;
        } catch (IOException e) {
            log.warn("샌드박스 이미지({})의 언어 버전을 읽지 못했습니다: {}", image, e.getMessage());
            return Map.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Map.of();
        }
    }

    @Override
    public BuildResult build(Map<String, String> sources) {
        return buildResult(exec("build", sources, queueWaitSeconds));
    }

    /** 입력 중 검사: 자리가 바로 비어 있을 때만 돈다(줄 선 요청이 있으면 양보). 못 얻어도 거절 횟수 지표는 올리지 않는다 */
    @Override
    public BuildResult check(Map<String, String> sources) {
        return buildResult(exec("build", sources, 0));
    }

    private BuildResult buildResult(Exec e) {
        List<String> lines = new ArrayList<>(e.compileLines.stream().map(SandboxRunner::hidePaths).toList());
        List<CompileDiagnostic> diags = diagnosticsOf(e.compileLines);
        if (e.compiled) lines.add("BUILD SUCCESSFUL" + (diags.isEmpty() ? "" : " (경고 " + diags.size() + "건)"));
        else lines.add("[ERROR] 컴파일에 실패했습니다.");
        return new BuildResult(e.compiled, lines, diags, e.millis);
    }

    private record Exec(boolean compiled, boolean timedOut, int exitCode, Integer junitExit, List<String> compileLines,
                        List<String> runLines, List<String> reports, List<TestCase> cases, long millis) {}

    private Exec exec(String mode, Map<String, String> sources, int waitSeconds) {
        acquireSlot(waitSeconds);
        running.incrementAndGet();
        long started = System.nanoTime();
        try {
            return execInContainer(mode, sources);
        } finally {
            running.decrementAndGet();
            slots.release();
            Timer.builder("pair_sandbox_run_seconds")
                    .description("샌드박스 컨테이너 실행 시간(자리 대기 제외)")
                    .tag("mode", mode)
                    .register(Metrics.globalRegistry)
                    .record(Duration.ofNanos(System.nanoTime() - started));
        }
    }

    private void acquireSlot(int waitSeconds) {
        try {
            if (!slots.tryAcquire(waitSeconds, TimeUnit.SECONDS)) {
                // waitSeconds 0 은 입력 중 검사: 응시자에게 보이는 거절이 아니므로 SandboxRejecting 경보의 지표를 올리지 않는다
                if (waitSeconds > 0) Metrics.counter("pair_sandbox_busy_total").increment();
                throw new BusyException("실행 요청이 많아 " + waitSeconds + "초 안에 자리를 얻지 못했습니다. 잠시 뒤 다시 시도해 주세요.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private Exec execInContainer(String mode, Map<String, String> sources) {
        long started = System.nanoTime(); // 대기 시간은 제외하고 실제 실행 시간만 잰다
        Path work = null;
        String name = containerPrefix + UUID.randomUUID();
        try {
            work = Files.createTempDirectory("pair-sbx-");
            Path src = work.resolve("src");
            writeSources(src, sources);
            String mark = "@@PAIR-" + UUID.randomUUID() + "@@";
            List<String> cmd = dockerRunCommand(name, mark, src.toRealPath(), mode);
            Process proc;
            try {
                proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            } catch (IOException ex) {
                throw new IllegalStateException("docker 를 실행하지 못했습니다 (" + dockerBin + "): " + ex.getMessage(), ex);
            }
            Collected c = new Collected(mark);
            Thread reader = Thread.ofPlatform().daemon().start(() -> {
                try (var r = proc.inputReader(StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = r.readLine()) != null) c.accept(line);
                } catch (IOException ignored) {
                    // 프로세스가 끝나면 스트림이 닫힌다
                }
            });
            boolean done = proc.waitFor(timeoutSeconds + STARTUP_GRACE_SECONDS, TimeUnit.SECONDS);
            if (!done) {
                killContainer(name);
                proc.destroyForcibly();
            }
            reader.join(2000);
            int exit = done ? proc.exitValue() : -1;
            if (c.compileResult == null && !done) {
                // 컴파일도 끝내지 못했다
                return new Exec(false, true, exit, c.junitExit, c.compileLines, c.runLines, c.reports, c.cases, elapsed(started));
            }
            if (c.compileResult == null) {
                throw new IllegalStateException("샌드박스 컨테이너가 실행되지 않았습니다 (exit " + exit + "): "
                        + String.join(" | ", c.compileLines.stream().limit(5).toList()));
            }
            return new Exec(c.compileResult, !done, exit, c.junitExit, c.compileLines, c.runLines, c.reports, c.cases, elapsed(started));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            killContainer(name);
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } finally {
            deleteQuietly(work);
        }
    }

    /**
     * 컨테이너를 만드는 명령. 이 서버가 중간에 죽어도 컨테이너가 영원히 남지 않게, 컨테이너 안에서도 {@code timeout} 으로 끝나는 시간을 건다.
     * 서버가 평소에 거는 제한(timeoutSeconds + 시작 여유)보다 5초 늦게 걸어서, 평소에는 서버가 먼저 정리하고 이 제한은 안전장치로만 쓰인다.
     */
    List<String> dockerRunCommand(String name, String mark, Path src, String mode) {
        long deadline = (long) timeoutSeconds + STARTUP_GRACE_SECONDS + CONTAINER_DEADLINE_MARGIN_SECONDS;
        return List.of(dockerBin, "run", "--rm", "--init", "--name", name,
                "--network", "none", "--memory", "512m", "--memory-swap", "512m", "--cpus", "1", "--pids-limit", "128",
                "--read-only", "--tmpfs", "/tmp:size=64m,exec,uid=10001",
                "--security-opt", "no-new-privileges", "--cap-drop", "ALL",
                "-e", "PAIR_MARK=" + mark,
                "-v", src + ":/workspace/src:ro",
                image, "timeout", "-k", "5", String.valueOf(deadline), "/opt/run.sh", mode);
    }

    /**
     * 서버가 시작될 때, 지난번에 이 서버가 죽으면서 남긴 실행 컨테이너({@code pair-run-*})를 지운다.
     * 시작 직후에는 진행 중인 실행이 없으므로 모두 지워도 된다. docker 가 없거나 실패해도 서버 시작을 막지 않는다.
     */
    @PostConstruct
    void removeLeftoverContainers() {
        try {
            Process ps = new ProcessBuilder(dockerBin, "ps", "-aq", "--filter", "name=" + containerPrefix).redirectErrorStream(true).start();
            String out = new String(ps.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!ps.waitFor(15, TimeUnit.SECONDS) || ps.exitValue() != 0) return;
            List<String> ids = out.lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
            if (ids.isEmpty()) return;
            List<String> cmd = new ArrayList<>(List.of(dockerBin, "rm", "-f"));
            cmd.addAll(ids);
            new ProcessBuilder(cmd).redirectErrorStream(true).start().waitFor(30, TimeUnit.SECONDS);
            log.warn("지난번에 남은 실행 컨테이너 {}개를 지웠습니다.", ids.size());
        } catch (IOException e) {
            // docker 를 실행하지 못하면 지울 것도 없다
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** POSIX 권한을 지원하는 파일 시스템(리눅스·맥)인지. Windows(NTFS)는 지원하지 않아 권한 설정을 건너뛴다 */
    private static final boolean POSIX = java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix");

    private static void chmod(Path p, String perm) throws IOException {
        if (POSIX) Files.setPosixFilePermissions(p, PosixFilePermissions.fromString(perm));
    }

    /**
     * 컨테이너가 읽을 수 있게 폴더 755, 파일 644 로 쓴다 (리눅스에서는 임시 폴더 기본 권한 700 이라 uid 10001 이 못 읽는다).
     * Windows 는 POSIX 권한이 없어 설정하지 않는다(Docker Desktop 이 마운트를 알아서 처리한다).
     */
    private static void writeSources(Path src, Map<String, String> sources) throws IOException {
        Files.createDirectories(src);
        chmod(src, "rwxr-xr-x");
        chmod(src.getParent(), "rwxr-xr-x");
        for (Map.Entry<String, String> e : sources.entrySet()) {
            if (!SourceLanguage.isAnySource(e.getKey()) && !OutputCases.isInput(e.getKey())) continue;
            Path p = src.resolve(e.getKey()).normalize();
            if (!p.startsWith(src)) continue; // ../ 로 작업 폴더 밖에 쓰지 못하게
            for (Path d = p.getParent(); !d.equals(src); d = d.getParent()) {
                Files.createDirectories(d);
                chmod(d, "rwxr-xr-x");
            }
            Files.writeString(p, e.getValue(), StandardCharsets.UTF_8);
            chmod(p, "rw-r--r--");
        }
    }

    private void killContainer(String name) {
        try {
            new ProcessBuilder(dockerBin, "rm", "-f", name).redirectErrorStream(true).start().waitFor(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // 컨테이너가 이미 없으면 무시한다
        }
    }

    /** 컴파일 출력에서 오류/경고 위치를 뽑는다. 출력에 열 번호가 없으면(javac) 다음다음 줄의 ^ 위치가 열 번호. */
    static List<CompileDiagnostic> diagnosticsOf(List<String> compileLines) {
        List<CompileDiagnostic> out = new ArrayList<>();
        for (int i = 0; i < compileLines.size(); i++) {
            Matcher m = DIAGNOSTIC.matcher(compileLines.get(i));
            if (!m.matches()) continue;
            long column = m.group(3) == null ? 0 : Long.parseLong(m.group(3));
            if (column == 0 && i + 2 < compileLines.size()) {
                String caretLine = compileLines.get(i + 2);
                if (caretLine.trim().equals("^")) column = caretLine.indexOf('^') + 1;
            }
            out.add(new CompileDiagnostic(m.group(1), Long.parseLong(m.group(2)), column, m.group(4), m.group(5)));
        }
        return out;
    }

    /** 컨테이너 출력 한 줄씩 받아 컴파일 출력 / 테스트 출력 / 리포트 XML 로 나눈다. */
    private static final class Collected {
        private final String compiledMark, failedMark, fileMark, endMark, exitMark, caseMark;
        final List<String> compileLines = new ArrayList<>();
        final List<String> runLines = new ArrayList<>();
        final List<String> reports = new ArrayList<>();
        final List<TestCase> cases = new ArrayList<>();
        /** 지금 받는 중인 사례의 "종료코드 이름". 리포트를 받는 중이면 null */
        private String[] currentCase;
        /** 표준 오류 머리 줄을 만난 사례 이름과 그 아래 모은 글. 같은 사례의 CASE 표식이 오면 사례에 붙인다 */
        private String errName;
        private StringBuilder errText;
        private String caseStderr;
        volatile Boolean compileResult;
        volatile Integer junitExit;
        private StringBuilder current;
        private int reportChars;

        Collected(String mark) {
            compiledMark = mark + " COMPILED";
            failedMark = mark + " COMPILE-FAILED";
            fileMark = mark + " FILE";
            endMark = mark + " END";
            exitMark = mark + " JUNIT-EXIT ";
            caseMark = mark + " CASE ";
        }

        synchronized void accept(String line) {
            if (compileResult == null) {
                if (line.equals(compiledMark)) compileResult = true;
                else if (line.equals(failedMark)) compileResult = false;
                else if (compileLines.size() < MAX_LINES) compileLines.add(line);
            } else if (current != null) {
                if (line.equals(endMark)) {
                    if (currentCase == null) reports.add(current.toString());
                    else cases.add(new TestCase(currentCase[1], currentCase[0].equals("0"), decode(current.toString()), exitCodeOf(currentCase[0]), caseStderr));
                    current = null;
                    currentCase = null;
                    caseStderr = null;
                } else if (reportChars < MAX_REPORT_CHARS) {
                    current.append(line).append('\n');
                    reportChars += line.length() + 1;
                }
            } else if (line.equals(fileMark)) {
                current = new StringBuilder();
            } else if (line.startsWith(caseMark)) {
                currentCase = line.substring(caseMark.length()).split(" ", 2);
                current = new StringBuilder();
                caseStderr = currentCase.length > 1 && currentCase[1].equals(errName) ? errText.toString() : null;
                errName = null;
            } else if (line.startsWith(exitMark)) {
                try { junitExit = Integer.parseInt(line.substring(exitMark.length()).trim()); } catch (NumberFormatException e) {
                    // junitExit 가 null 로 남으면 아래에서 "비정상 종료"로 처리한다
                    log.debug("JUnit 종료 코드를 읽지 못했습니다: {}", line);
                }
            } else if (errName != null) {
                if (errText.length() < MAX_STDERR_CHARS) errText.append(hidePaths(line)).append('\n');
            } else if (STDERR_HEADER.matcher(line).matches()) {
                errName = line.substring("── ".length(), line.length() - " (표준 오류)".length());
                errText = new StringBuilder();
            } else if (runLines.size() < MAX_LINES) {
                runLines.add(hidePaths(line));
            }
        }
    }

    /** 컨테이너 안 경로 {@code /workspace/src/} 는 응시자 작업 폴더 기준으로 보이게 한다(src/main.py) */
    static String hidePaths(String line) {
        return line.replace("/workspace/src/", "").replace("/workspace/src", ".");
    }

    private static Integer exitCodeOf(String code) {
        try {
            return Integer.valueOf(code);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 사례 출력(base64). 잘려서 풀 수 없으면 빈 출력으로 본다 */
    private static String decode(String base64) {
        try {
            return new String(java.util.Base64.getMimeDecoder().decode(base64), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    static long elapsed(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    static void deleteQuietly(Path dir) {
        if (dir == null) return;
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // 임시 폴더 정리 실패는 무시한다
        }
    }
}
