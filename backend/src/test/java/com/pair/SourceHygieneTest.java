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
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 소스 텍스트 규칙. 기존 위반은 허용 목록에 두고 새 위반만 실패시킨다.
 * 허용 목록에서 항목을 지우는 것은 언제나 환영이고, 새 항목을 넣으려면 팀 합의가 필요하다.
 */
class SourceHygieneTest {

    /** 같은 import 가 두 번 있는 기존 파일(담당자가 고치면 지운다) */
    private static final Set<String> DUPLICATE_IMPORT_ALLOWED = Set.of("src/test/java/com/pair/infra/sandbox/SandboxCleanupTest.java");

    /** 필드 @Autowired 를 쓰는 기존 파일. 생성자 주입으로 바꾸면 지운다 */
    private static final Set<String> FIELD_INJECTION_ALLOWED = Set.of("src/main/java/com/pair/domain/scoring/service/ScoringService.java");

    @Test
    @DisplayName("같은 import 를 두 번 쓰지 않는다")
    void noDuplicateImports() throws IOException {
        List<String> bad = new ArrayList<>();
        for (Path f : javaFiles("src/main/java", "src/test/java")) {
            Set<String> seen = new HashSet<>();
            for (String line : Files.readAllLines(f)) {
                if (line.startsWith("import ") && !seen.add(line.strip())) {
                    bad.add(rel(f) + ": " + line.strip());
                    break;
                }
            }
        }
        bad.removeIf(b -> DUPLICATE_IMPORT_ALLOWED.stream().anyMatch(b::startsWith));
        assertThat(bad).as("중복 import. 한 줄만 남기세요 (병합 때 같은 줄이 두 번 들어오기 쉽습니다)").isEmpty();
    }

    @Test
    @DisplayName("필드에 @Autowired 를 쓰지 않는다")
    void noFieldInjection() throws IOException {
        List<String> bad = new ArrayList<>();
        for (Path f : javaFiles("src/main/java")) {
            List<String> lines = Files.readAllLines(f);
            for (int i = 0; i + 1 < lines.size(); i++) {
                if (lines.get(i).strip().equals("@Autowired") && lines.get(i + 1).strip().matches("private .*;")) {
                    bad.add(rel(f) + ":" + (i + 1));
                }
            }
        }
        bad.removeIf(b -> FIELD_INJECTION_ALLOWED.stream().anyMatch(b::startsWith));
        assertThat(bad).as("필드 주입. private final 필드 + 생성자(@RequiredArgsConstructor)로 받으세요").isEmpty();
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
