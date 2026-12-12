package com.pair.infra.sandbox;

import static com.pair.infra.sandbox.SandboxRunner.deleteQuietly;
import static com.pair.infra.sandbox.SandboxRunner.elapsed;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.pair.global.config.PairProperties;

/**
 * 응시자 코드를 javac 로 컴파일하고 별도 JVM 에서 JUnit 콘솔 런처로 테스트를 돌린다.
 * 파일럿(혼자 검증) 전용: 격리 없이 이 컴퓨터에서 바로 실행한다.
 * 설정 {@code pair.run.mode=local}일 때 쓴다. 격리 컨테이너로 실행하려면 {@code docker} ({@link SandboxRunner}).
 */
@Component
@ConditionalOnProperty(prefix = "pair.run", name = "mode", havingValue = "local", matchIfMissing = true)
@SuppressWarnings("java:S5443") // createTempDirectory 는 소유자만 접근하는 폴더(0700)를 만든다
public class LocalJvmRunner implements CodeRunner {

    private final int timeoutSeconds;
    private final List<String> jvmArgs;

    @org.springframework.beans.factory.annotation.Autowired
    public LocalJvmRunner(PairProperties props, @org.springframework.beans.factory.annotation.Value("${pair.env-name:local}") String envName) {
        this(props);
        requireNotProduction(envName);
    }

    /** 직접 만들 때(테스트 등): 운영 여부는 보지 않는다 */
    public LocalJvmRunner(PairProperties props) {
        this(props.run().timeoutSeconds(), List.of());
    }

    /** 운영(pair.env-name=prod)에서 local 실행은 격리가 없어 앱 서버가 시작하지 않게 막는다 */
    static void requireNotProduction(String envName) {
        if ("prod".equalsIgnoreCase(envName)) {
            throw new IllegalStateException("운영(pair.env-name=prod)에서는 pair.run.mode=local 을 쓸 수 없습니다(격리 없이 앱 서버에서 코드가 실행됩니다). PAIR_RUN_MODE 를 remote 또는 docker 로 두세요.");
        }
    }

    /** 직접 만들 때(스프링 빈이 아님): 시간 제한과 테스트 JVM 에 더할 옵션(예: -Xmx256m). 과제 생성기 전용 실행 장치가 쓴다 */
    public LocalJvmRunner(int timeoutSeconds, List<String> jvmArgs) {
        this.timeoutSeconds = timeoutSeconds;
        this.jvmArgs = List.copyOf(jvmArgs);
    }

    @Override
    public Map<String, String> versions() {
        return RuntimeVersions.serverJvm();
    }

    /** 하위 JVM 이 부모에게서 물려받아도 되는 환경 변수 이름. 비밀이 들어올 수 있는 나머지(DB 비밀번호, API 키 등)는 모두 버린다 */
    private static final List<String> ENV_ALLOWED = List.of("PATH", "JAVA_HOME", "SystemRoot", "SYSTEMROOT", "windir", "COMSPEC", "LANG", "LC_ALL");

    /** 하위 프로세스에 줄 환경: 허용 목록의 값만 부모에서 가져오고, 임시 폴더는 이 실행의 작업 폴더로 고정한다 */
    static Map<String, String> minimalEnvironment(Map<String, String> parent, Path work) {
        Map<String, String> env = new java.util.LinkedHashMap<>();
        for (String name : ENV_ALLOWED) {
            String v = parent.get(name);
            if (v != null) env.put(name, v);
        }
        String tmp = work.toString();
        env.put("TMPDIR", tmp);
        env.put("TEMP", tmp);
        env.put("TMP", tmp);
        env.put("HOME", tmp);
        return env;
    }

    /**
     * @param sources 컴파일할 .java 파일들 (상대 경로 → 내용)
     */
    @Override
    public RunResult run(Map<String, String> sources) {
        requireJava(sources);
        long started = System.nanoTime();
        Path work = null;
        try {
            work = Files.createTempDirectory("pair-run-");
            Path src = work.resolve("src");
            Path out = work.resolve("classes");
            Path reports = work.resolve("reports");
            Files.createDirectories(out);
            List<Path> files = writeJavaSources(sources, src);
            List<String> lines = new ArrayList<>();
            List<CompileDiagnostic> diags = new ArrayList<>();
            lines.add("$ javac (" + files.size() + " files)");
            String junitJar = junitConsoleJar();
            if (!compile(files, src, out, junitJar, lines, diags)) {
                return new RunResult(false, lines, 0, 0, List.of(), diags, elapsed(started));
            }
            lines.add("$ junit execute --scan-class-path");
            String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            List<String> cmd = new ArrayList<>();
            cmd.add(javaBin);
            cmd.addAll(jvmArgs);
            cmd.addAll(SandboxOptions.JVM_ARGS);
            cmd.addAll(List.of(
                    "-jar", junitJar, "execute",
                    "--class-path", out.toString(),
                    "--scan-class-path",
                    "--disable-banner",
                    "--disable-ansi-colors",
                    "--details=tree",
                    "--details-theme=ascii",
                    "--reports-dir", reports.toString()));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.environment().clear();
            pb.environment().putAll(minimalEnvironment(System.getenv(), work));
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            Thread reader = Thread.ofPlatform().daemon().start(() -> {
                try (var r = proc.inputReader(StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        synchronized (lines) {
                            if (lines.size() < 400) lines.add(line);
                        }
                    }
                } catch (IOException ignored) {
                    // 프로세스가 끝나면 스트림이 닫힌다
                }
            });
            boolean done = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!done) {
                proc.descendants().forEach(ProcessHandle::destroyForcibly);
                proc.destroyForcibly();
                reader.join(2000);
                lines.add("[TIMEOUT] " + timeoutSeconds + "초 안에 끝나지 않아 실행을 중단했습니다. 교착 상태일 수 있습니다.");
                List<TestCase> tests = JunitReports.parseDir(reports);
                long passed = tests.stream().filter(TestCase::passed).count();
                return new RunResult(true, lines, (int) passed, Math.max(1, tests.size() - (int) passed), tests, diags, elapsed(started));
            }
            reader.join(2000);
            List<TestCase> tests = JunitReports.parseDir(reports);
            int passed = (int) tests.stream().filter(TestCase::passed).count();
            int failed = tests.size() - passed;
            return new RunResult(true, lines, passed, failed, tests, diags, elapsed(started));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } finally {
            deleteQuietly(work);
        }
    }

    @Override
    public BuildResult build(Map<String, String> sources) {
        requireJava(sources);
        long started = System.nanoTime();
        Path work = null;
        try {
            work = Files.createTempDirectory("pair-build-");
            Path src = work.resolve("src");
            Path out = work.resolve("classes");
            Files.createDirectories(out);
            List<Path> files = writeJavaSources(sources, src);
            List<String> lines = new ArrayList<>();
            List<CompileDiagnostic> diags = new ArrayList<>();
            lines.add("$ javac (" + files.size() + " files)");
            boolean ok = compile(files, src, out, junitConsoleJar(), lines, diags);
            if (ok) lines.add("BUILD SUCCESSFUL" + (diags.isEmpty() ? "" : " (경고 " + diags.size() + "건)"));
            return new BuildResult(ok, lines, diags, elapsed(started));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deleteQuietly(work);
        }
    }

    private static List<Path> writeJavaSources(Map<String, String> sources, Path src) throws IOException {
        List<Path> files = new ArrayList<>();
        for (Map.Entry<String, String> e : sources.entrySet()) {
            if (!e.getKey().endsWith(".java")) continue;
            Path p = resolveInside(src, e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue(), StandardCharsets.UTF_8);
            files.add(p);
        }
        return files;
    }

    /** 받은 상대 경로를 작업 폴더 안의 경로로 바꾼다. ../ 나 절대 경로로 폴더 밖을 가리키면 거부한다 */
    static Path resolveInside(Path root, String name) {
        Path base = root.toAbsolutePath().normalize();
        Path p;
        try {
            p = base.resolve(name).normalize();
        } catch (java.nio.file.InvalidPathException e) {
            throw new SandboxInputException("작업 폴더 밖 경로는 쓸 수 없습니다: " + name, e);
        }
        if (!p.startsWith(base) || p.equals(base)) {
            throw new SandboxInputException("작업 폴더 밖 경로는 쓸 수 없습니다: " + name);
        }
        return p;
    }

    private static void requireJava(Map<String, String> sources) {
        if (OutputCases.isOutputTask(sources.keySet())) {
            throw new IllegalStateException("출력 비교형 과제는 pair.run.mode=docker 또는 remote 에서만 실행합니다.");
        }
        if (SourceLanguage.of(sources.keySet()) != SourceLanguage.JAVA) {
            throw new IllegalStateException("Python·C++ 과제는 pair.run.mode=docker 또는 remote 에서만 실행합니다.");
        }
    }

    private boolean compile(List<Path> files, Path srcRoot, Path out, String classpath, List<String> lines,
                            List<CompileDiagnostic> diags) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            lines.add("[ERROR] JDK 컴파일러를 찾을 수 없습니다. JRE 가 아니라 JDK 로 백엔드를 실행하세요.");
            return false;
        }
        DiagnosticCollector<JavaFileObject> diags_ = new DiagnosticCollector<>();
        try (StandardJavaFileManager fm = compiler.getStandardFileManager(diags_, null, StandardCharsets.UTF_8)) {
            StringWriter w = new StringWriter();
            List<String> options = new ArrayList<>(SandboxOptions.JAVAC_ARGS);
            options.addAll(List.of("-d", out.toString(), "-cp", classpath));
            boolean ok = compiler.getTask(w, fm, diags_, options,
                    null, fm.getJavaFileObjectsFromPaths(files)).call();
            diagnosticsOf(diags_, srcRoot, lines, diags);
            if (!ok) lines.add("[ERROR] 컴파일에 실패했습니다.");
            return ok;
        }
    }

    private static void diagnosticsOf(DiagnosticCollector<JavaFileObject> collector, Path srcRoot,
                                      List<String> lines, List<CompileDiagnostic> out) {
        collector.getDiagnostics().forEach(d -> {
            String file = "";
            if (d.getSource() != null) {
                Path p = Path.of(d.getSource().toUri());
                file = p.startsWith(srcRoot) ? srcRoot.relativize(p).toString().replace(java.io.File.separatorChar, '/') : p.getFileName().toString();
            }
            String severity = d.getKind() == javax.tools.Diagnostic.Kind.ERROR ? "error" : "warning";
            String msg = d.getMessage(java.util.Locale.KOREAN);
            lines.add("[" + severity.toUpperCase() + "] " + file + ":" + d.getLineNumber() + ":" + d.getColumnNumber() + " " + msg);
            out.add(new CompileDiagnostic(file, d.getLineNumber(), d.getColumnNumber(), severity, msg));
        });
    }

    static String junitConsoleJar() {
        try {
            Class<?> launcher = Class.forName("org.junit.platform.console.ConsoleLauncher");
            return Path.of(launcher.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (Exception e) {
            throw new IllegalStateException("junit-platform-console-standalone jar 를 찾지 못했습니다.", e);
        }
    }

}
