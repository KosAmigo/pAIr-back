package com.pair;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 주석 규칙. 과제 생성 배치 번호 같은 이력은 코드가 아니라 git 기록과 커밋 메시지에 둔다 */
class CommentRulesTest {

    private static final Pattern COMMENT_LINE = Pattern.compile("^\\s*(//|/\\*|\\*).*");
    private static final Pattern TRAILING_COMMENT = Pattern.compile(".*\\s//\\s.*");
    private static final Pattern BATCH_ID = Pattern.compile("\\bg[0-9]{2}\\b", Pattern.CASE_INSENSITIVE);

    @Test
    @DisplayName("주석에 생성 배치 번호(g33 등)를 적지 않는다")
    void noBatchIdsInComments() throws IOException {
        List<String> bad = new ArrayList<>();
        for (String root : List.of("src/main/java", "src/test/java")) {
            try (Stream<Path> files = Files.walk(Paths.get(root))) {
                for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                    List<String> lines = Files.readAllLines(f);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        boolean comment = COMMENT_LINE.matcher(line).matches() || TRAILING_COMMENT.matcher(line).matches();
                        if (comment && BATCH_ID.matcher(line).find()) bad.add(f.toString().replace('\\', '/') + ":" + (i + 1));
                    }
                }
            }
        }
        assertThat(bad).as("배치 번호가 든 주석. 이유만 남기고 번호·날짜는 지우세요(이력은 커밋 메시지에). 회귀를 막고 싶으면 번호 대신 테스트 이름에 상황을 적으세요").isEmpty();
    }
}
