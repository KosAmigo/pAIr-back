package com.pair;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 소스 텍스트 규칙. 기존 위반은 허용 목록에 두고 새 위반만 실패시킨다.
 * 허용 목록에서 항목을 지우는 것은 언제나 환영이고, 새 항목을 넣으려면 팀 합의가 필요하다.
 */
class SourceHygieneTest {

    /** 같은 import 가 두 번 있는 기존 파일(담당자가 고치면 지운다) */
    private static final Set<String> DUPLICATE_IMPORT_ALLOWED = Set.of();

    /** 필드 @Autowired 를 쓰는 기존 파일. 생성자 주입으로 바꾸면 지운다 */
    private static final Set<String> FIELD_INJECTION_ALLOWED = Set.of("src/main/java/com/pair/domain/scoring/service/ScoringService.java");

    /** 1분 창 정리를 직접 짠 기존 파일(RateWindowService 로 바꾸면 지운다) */
    private static final Set<String> RATE_WINDOW_COPY_ALLOWED = Set.of(
            "src/main/java/com/pair/domain/auth/service/LoginAttemptService.java",
            "src/main/java/com/pair/global/security/IpRateLimitInterceptor.java",
            "src/main/java/com/pair/domain/taskgen/service/TaskSuggestionService.java");

    /** 안 쓰는 import 가 남은 기존 파일 */
    private static final Set<String> UNUSED_IMPORT_ALLOWED = Set.of();

    @Test
    @DisplayName("같은 import 를 두 번 쓰지 않는다")
    void noDuplicateImports() throws IOException {
        List<String> bad = new ArrayList<>();
        for (Path f : javaFiles("src/main/java", "src/test/java")) {
            String dup = firstDuplicateImport(sourceLines(f));
            if (dup != null) bad.add(rel(f) + ": " + dup);
        }
        bad.removeIf(b -> DUPLICATE_IMPORT_ALLOWED.stream().anyMatch(b::startsWith));
        assertThat(bad).as("중복 import. 한 줄만 남기세요 (병합 때 같은 줄이 두 번 들어오기 쉽습니다)").isEmpty();
    }

    @Test
    @DisplayName("필드에 @Autowired 를 쓰지 않는다")
    void noFieldInjection() throws IOException {
        List<String> bad = new ArrayList<>();
        for (Path f : javaFiles("src/main/java")) {
            List<String> lines = sourceLines(f);
            for (int i = 0; i + 1 < lines.size(); i++) {
                if (lines.get(i).strip().equals("@Autowired") && lines.get(i + 1).strip().matches("private .*;")) {
                    bad.add(rel(f) + ":" + (i + 1));
                }
            }
        }
        bad.removeIf(b -> FIELD_INJECTION_ALLOWED.stream().anyMatch(b::startsWith));
        assertThat(bad).as("필드 주입. private final 필드 + 생성자(@RequiredArgsConstructor)로 받으세요").isEmpty();
    }

    @Test
    @DisplayName("호출 횟수 제한의 1분 창을 새로 짜지 않는다")
    void noRateWindowCopies() throws IOException {
        List<String> bad = new ArrayList<>();
        for (Path f : javaFiles("src/main/java")) {
            String path = rel(f);
            if (path.endsWith("/RateWindowService.java") || RATE_WINDOW_COPY_ALLOWED.contains(path)) continue;
            if (Files.readString(f).contains("peekFirst()")) bad.add(path);
        }
        assertThat(bad).as("peekFirst() 로 1분 창을 직접 정리하지 마세요. RateWindowService.prune/waitSeconds 를 쓰세요"
                + " (같은 코드를 5곳에 복사했다가 빈 큐 NPE 를 5곳에서 고친 적이 있습니다)").isEmpty();
    }

    @Test
    @DisplayName("안 쓰는 import 를 두지 않는다")
    void noUnusedImports() throws IOException {
        List<String> bad = new ArrayList<>();
        for (Path f : javaFiles("src/main/java", "src/test/java")) {
            String path = rel(f);
            if (UNUSED_IMPORT_ALLOWED.contains(path)) continue;
            List<String> lines = sourceLines(f);
            String body = String.join("\n", lines.stream().filter(l -> !l.startsWith("import ")).toList());
            for (String line : lines) {
                if (!line.startsWith("import ") || line.endsWith(".*;")) continue;
                String name = line.substring(line.lastIndexOf('.') + 1, line.length() - 1);
                if (!Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(body).find()) {
                    bad.add(path + ": " + line.strip());
                }
            }
        }
        assertThat(bad).as("안 쓰는 import. 지우세요 (기능을 지울 때 import 가 남는 일이 반복됐습니다)").isEmpty();
    }

    @Test
    @DisplayName("텍스트 블록 안의 import 는 세지 않고, 진짜 중복은 잡는다")
    void textBlockImportsAreIgnored() {
        List<String> inBlock = List.of(
                "import a.B;",
                "String code = \"\"\"",
                "        import x.Y;",
                "        import x.Y;",
                "        \"\"\";");
        assertThat(firstDuplicateImport(stripTextBlocks(inBlock))).isNull();

        List<String> real = List.of("import a.B;", "import a.B;");
        assertThat(firstDuplicateImport(stripTextBlocks(real))).isEqualTo("import a.B;");
    }

    private static String firstDuplicateImport(List<String> lines) {
        Set<String> seen = new HashSet<>();
        for (String line : lines) {
            if (line.startsWith("import ") && !seen.add(line.strip())) return line.strip();
        }
        return null;
    }

    /** 파일 줄을 읽되 텍스트 블록(여는 줄과 닫는 줄 사이) 안의 줄은 빈 줄로 바꾼다. 줄 번호는 그대로 둔다. */
    private static List<String> sourceLines(Path f) throws IOException {
        return stripTextBlocks(Files.readAllLines(f));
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

    private static List<Path> javaFiles(String... roots) throws IOException {
        List<Path> out = new ArrayList<>();
        for (String root : roots) {
            try (Stream<Path> s = Files.walk(Paths.get(root))) {
                s.filter(p -> p.toString().endsWith(".java")).forEach(out::add);
            }
        }
        return out;
    }

    private static String rel(Path p) {
        return p.toString().replace('\\', '/');
    }
}
