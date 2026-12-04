package com.pair.infra.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class LocalJvmRunnerPathTest {

    private final Path root = Path.of("build", "work", "src").toAbsolutePath();

    @Test
    void 정상_하위_경로는_작업_폴더_안으로_풀린다() {
        assertThat(LocalJvmRunner.resolveInside(root, "com/pair/A.java"))
                .isEqualTo(root.resolve("com/pair/A.java"));
        assertThat(LocalJvmRunner.resolveInside(root, "a/../B.java"))
                .isEqualTo(root.resolve("B.java"));
    }

    @Test
    void 상위_폴더로_나가는_경로는_거부한다() {
        assertThatThrownBy(() -> LocalJvmRunner.resolveInside(root, "../x.java"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("작업 폴더 밖 경로는 쓸 수 없습니다: ../x.java");
        assertThatThrownBy(() -> LocalJvmRunner.resolveInside(root, "a/../../x.java"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 절대_경로는_거부한다() {
        String abs = root.getRoot().resolve("evil").resolve("X.java").toString();
        assertThatThrownBy(() -> LocalJvmRunner.resolveInside(root, abs))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("작업 폴더 밖 경로는 쓸 수 없습니다");
    }

    @Test
    void build_는_폴더_밖_경로를_컴파일_전에_거부한다() {
        LocalJvmRunner runner = new LocalJvmRunner(10, List.of());
        assertThatThrownBy(() -> runner.build(Map.of("../x.java", "class X {}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("작업 폴더 밖 경로는 쓸 수 없습니다");
    }
}
