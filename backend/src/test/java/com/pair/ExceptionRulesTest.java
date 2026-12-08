package com.pair;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 업무 오류를 JDK 예외로 던지지 않게 막는 래칫. domain 의 controller/service 에서
 * IllegalArgumentException, IllegalStateException, NoSuchElementException 을 만드는 곳(orElseThrow 람다 안 포함)과 인자 없는 orElseThrow() 를
 * 파일별로 세어, 기준선({@value #BASELINE})보다 늘면 실패하고 줄었는데 기준선이 그대로여도 실패한다(줄인 만큼 기준선도 줄인다).
 * 기준선 다시 만들기: UPDATE_EXCEPTION_BASELINE=true 로 이 테스트를 돌린다(방법은 pAIr-back/CLAUDE.md 의 Errors 절).
 */
class ExceptionRulesTest {

    static final String BASELINE = "src/test/resources/exception-baseline.txt";

    private static final Pattern JDK_THROW = Pattern.compile(
            "\\bnew\\s+(?:java\\.lang\\.|java\\.util\\.)?(IllegalArgumentException|IllegalStateException|NoSuchElementException)\\s*\\(");
    private static final Pattern BARE_OR_ELSE_THROW = Pattern.compile("\\.orElseThrow\\(\\s*\\)");

    private static final String HOW_TO_FIX = """
            업무 오류(사용자에게 보여 줄 수 있는 예상된 오류)는 JDK 예외 대신 global/error 의 BusinessException 하위로 던지세요:
              - 없음: domain/<f>/exception/ 에 XxxNotFoundException extends NotFoundException (code 예: TASK_NOT_FOUND)
              - 업무 규칙 위반: 이름 있는 예외 (예: ExamAlreadyStartedException extends ConflictException)
              - 단순 입력 오류: new BadRequestException("메시지")
              - Optional 비었음: orElseThrow(() -> new XxxNotFoundException(...))
            일어나면 버그인 것(설정 누락, 직렬화 실패, 도달 불가 분기)은 JDK 예외 그대로 두되, 팀과 상의해 기준선(%s)에 사유와 함께 올리세요.
            """.formatted(BASELINE);

    @Test
    @DisplayName("domain 의 controller·service 에 JDK 예외 throw 가 기준선보다 늘지 않는다")
    void jdkExceptionsDoNotGrow() throws IOException {
        Map<String, Integer> actual = count();
        if (updateRequested()) {
            write(actual);
            return;
        }
        Map<String, Integer> baseline = read();
        List<String> grown = new ArrayList<>();
        List<String> shrunk = new ArrayList<>();
        for (Map.Entry<String, Integer> e : actual.entrySet()) {
            int allowed = baseline.getOrDefault(e.getKey(), 0);
            if (e.getValue() > allowed) grown.add(e.getKey() + ": " + allowed + " -> " + e.getValue());
        }
        for (Map.Entry<String, Integer> e : baseline.entrySet()) {
            int now = actual.getOrDefault(e.getKey(), 0);
            if (now < e.getValue()) shrunk.add(e.getKey() + ": " + e.getValue() + " -> " + now);
        }
        assertThat(grown).as("JDK 예외 throw 가 늘었습니다.\n" + HOW_TO_FIX).isEmpty();
        assertThat(shrunk).as("JDK 예외가 줄었습니다. 기준선도 줄이세요(UPDATE_EXCEPTION_BASELINE=true 로 이 테스트를 다시 돌리면 갱신됩니다).").isEmpty();
    }

    @Test
    @DisplayName("세는 규칙: 주석·텍스트 블록은 빼고, JDK 예외 생성(throw, orElseThrow 람다 포함)과 인자 없는 orElseThrow 를 센다")
    void countingRules() {
        List<String> lines = List.of(
                "throw new IllegalArgumentException(\"a\");",
                "throw new java.util.NoSuchElementException(\"b\");",
                "return repo.find().orElseThrow();",
                "return repo.find().orElseThrow(() -> new NotFoundException(\"c\"));",
                "return repo.find().orElseThrow(() -> new NoSuchElementException(\"e\"));",
                "// throw new IllegalStateException(\"주석\");",
                "throw new BadRequestException(\"d\");");
        assertThat(countLines(lines)).isEqualTo(4);
    }

    private static boolean updateRequested() {
        return "true".equals(System.getenv("UPDATE_EXCEPTION_BASELINE")) || Boolean.getBoolean("updateExceptionBaseline");
    }

    private static Map<String, Integer> count() throws IOException {
        Map<String, Integer> out = new TreeMap<>();
        Path root = Paths.get("src/main/java/com/pair/domain");
        try (Stream<Path> s = Files.walk(root)) {
            for (Path f : s.filter(p -> p.toString().endsWith(".java")).toList()) {
                String path = f.toString().replace('\\', '/');
                if (!path.contains("/controller/") && !path.contains("/service/")) continue;
                int n = countLines(stripTextBlocks(Files.readAllLines(f, StandardCharsets.UTF_8)));
                if (n > 0) out.put(path, n);
            }
        }
        return out;
    }

    private static int countLines(List<String> lines) {
        int n = 0;
        for (String line : lines) {
            String t = line.strip();
            if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) continue;
            n += matches(JDK_THROW, t) + matches(BARE_OR_ELSE_THROW, t);
        }
        return n;
    }

    private static int matches(Pattern p, String s) {
        int n = 0;
        var m = p.matcher(s);
        while (m.find()) n++;
        return n;
    }

    private static List<String> stripTextBlocks(List<String> lines) {
        List<String> out = new ArrayList<>(lines.size());
        boolean inBlock = false;
        for (String line : lines) {
            int delimiters = line.split("\"\"\"", -1).length - 1;
            if (inBlock && delimiters == 0) {
                out.add("");
                continue;
            }
            out.add(line);
            if (delimiters % 2 == 1) inBlock = !inBlock;
        }
        return out;
    }

    private static Map<String, Integer> read() throws IOException {
        Map<String, Integer> out = new TreeMap<>();
        for (String line : Files.readAllLines(Paths.get(BASELINE), StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            int sp = line.lastIndexOf(' ');
            out.put(line.substring(0, sp), Integer.parseInt(line.substring(sp + 1).strip()));
        }
        return out;
    }

    private static void write(Map<String, Integer> counts) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("# 파일별 JDK 예외 throw 허용 개수(경로 개수). 줄이는 것만 환영. 다시 만들기: UPDATE_EXCEPTION_BASELINE=true 로 ExceptionRulesTest 실행");
        counts.forEach((k, v) -> lines.add(k + " " + v));
        Files.write(Paths.get(BASELINE), lines, StandardCharsets.UTF_8);
    }
}
