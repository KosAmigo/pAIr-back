package com.pair.domain.attempt.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class SectionsFilledTest {

    private static final List<String> HEADINGS = List.of("## 원인", "## 해결");

    @Test
    void 제목마다_본문이_있으면_채워진_것() {
        assertThat(AttemptService.sectionsFilled("## 원인\n캐시 오류\n## 해결\n키를 바꿈", HEADINGS)).isTrue();
    }

    @Test
    void 본문이_비어_있으면_채워지지_않은_것() {
        assertThat(AttemptService.sectionsFilled("## 원인\n\n## 해결\n키를 바꿈", HEADINGS)).isFalse();
    }

    @Test
    void 제목_글자가_본문에_먼저_나와도_제목_줄을_찾는다() {
        String doc = "머리말에 ## 원인 이라고 적어 둠\n## 원인\n캐시 오류\n## 해결\n키를 바꿈";
        assertThat(AttemptService.sectionsFilled(doc, HEADINGS)).isTrue();
    }

    @Test
    void 본문에만_있고_제목_줄이_없으면_채워지지_않은_것() {
        assertThat(AttemptService.sectionsFilled("메모: ## 원인 ## 해결 메모\n더 쓴 글", HEADINGS)).isFalse();
    }
}
