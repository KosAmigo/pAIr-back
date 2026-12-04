package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class EvidenceFormatServiceTest {

    @Test
    void 대화_턴은_자리수를_맞춘_hash_T_로_통일한다() {
        assertThat(EvidenceFormatService.normalize(List.of("T5", "#T05", "#t5", "턴 5", "#T12")))
                .containsExactly("#T05", "#T12");
    }

    @Test
    void 후속_질문은_문항_점수와_헷갈리지_않게_후속_Q_로_쓴다() {
        assertThat(EvidenceFormatService.normalize(List.of("Q1", "Q01", "후속 Q1", "q2", "후속Q3")))
                .containsExactly("후속 Q1", "후속 Q2", "후속 Q3");
    }

    @Test
    void 이벤트_요약_글은_한글로_푼다() {
        assertThat(EvidenceFormatService.normalize(List.of("run passed=3 failed=0 compiled=true", "00:12:03 run passed=2 failed=1 compiled=true",
                "run passed=0 failed=0 compiled=false", "build compiled=false", "save src/Main.java (120자)", "save X.java")))
                .containsExactly("실행: 공개 3개 통과", "실행: 공개 2개 통과, 1개 실패", "실행: 컴파일 실패", "빌드: 컴파일 실패", "src/Main.java 저장", "X.java 저장");
    }

    @Test
    void 수정_제안_이벤트는_그_대화_턴으로() {
        assertThat(EvidenceFormatService.normalize(List.of("aiEdit #T07 수정 제안 적용 src/Main.java"))).containsExactly("#T07");
    }

    @Test
    void 파일_이름은_그대로_두고_run_으로_시작하는_파일명을_이벤트로_착각하지_않는다() {
        assertThat(EvidenceFormatService.normalize(List.of("NOTES.md", "run.sh", "build.gradle", "save.txt", "src/Main.java")))
                .containsExactly("NOTES.md", "run.sh", "build.gradle", "save.txt", "src/Main.java");
    }

    @Test
    void 빈_근거와_null_은_버리고_같은_근거는_한_번만() {
        assertThat(EvidenceFormatService.normalize(Arrays.asList("T1", " ", null, "#T01"))).containsExactly("#T01");
        assertThat(EvidenceFormatService.normalize(null)).isEmpty();
    }
}
