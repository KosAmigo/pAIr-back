package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TextClipServiceTest {

    @Test
    void 길이를_넘으면_자르고_말줄임표를_붙인다() {
        assertThat(TextClipService.clip("가나다라마", 3)).isEqualTo("가나다…");
        assertThat(TextClipService.clip("가나다", 3)).isEqualTo("가나다");
        assertThat(TextClipService.clip(null, 3)).isEmpty();
    }

    @Test
    void 월일_정규식은_앞이_숫자나_하이픈이면_잡지_않는다() {
        assertThat(DateParseService.MONTH_DAY.matcher("마감은 3월 15일입니다").find()).isTrue();
        assertThat(DateParseService.MONTH_DAY.matcher("2026-3월 15일").find()).isFalse();
        assertThat(DateParseService.MONTH_DAY.matcher("13월 5일").find()).isFalse();
    }
}
