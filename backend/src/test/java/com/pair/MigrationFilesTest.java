package com.pair;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Flyway 마이그레이션 파일 이름 검사. H2 테스트는 Flyway 를 돌리지 않아, 번호가 겹쳐도 서버를 켜기 전까지 드러나지 않는다 */
class MigrationFilesTest {

    private static final Pattern NAME = Pattern.compile("V(\\d+)__[a-z0-9_]+\\.sql");

    @Test
    @DisplayName("마이그레이션 번호가 겹치지 않고 이름이 V<번호>__영문_소문자.sql 형식이다")
    void migrationNamesAreUnique() throws IOException {
        List<String> names;
        try (Stream<Path> files = Files.list(Paths.get("src/main/resources/db/migration"))) {
            names = files.map(p -> p.getFileName().toString()).toList();
        }
        assertThat(problems(names))
                .as("번호가 겹치면 develop 에서 가장 큰 번호 + 1 로 파일 이름을 바꾸세요(RDS 에 이미 적용된 파일은 이름을 바꾸지 마세요)")
                .isEmpty();
    }

    @Test
    @DisplayName("검사가 실제로 있었던 실수(V44 번호 중복)를 잡는다")
    void catchesDuplicateNumber() {
        assertThat(problems(List.of("V43__a.sql", "V44__vision_server_requests.sql", "V44__other.sql")))
                .hasSize(1).first().asString().contains("V44");
        assertThat(problems(List.of("V1__ok.sql", "V2_bad_name.sql"))).hasSize(1);
    }

    private static List<String> problems(List<String> names) {
        List<String> out = new ArrayList<>();
        Map<Integer, String> seen = new HashMap<>();
        for (String n : names) {
            Matcher m = NAME.matcher(n);
            if (!m.matches()) {
                out.add("이름 형식 위반: " + n);
                continue;
            }
            String prev = seen.put(Integer.parseInt(m.group(1)), n);
            if (prev != null) out.add("번호 중복 V" + m.group(1) + ": " + prev + " / " + n);
        }
        return out;
    }
}
