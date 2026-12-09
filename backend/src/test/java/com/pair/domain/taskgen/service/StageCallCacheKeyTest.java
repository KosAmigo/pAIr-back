package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pair.domain.taskgen.service.TaskPipelineService.Stage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class StageCallCacheKeyTest {

    @Test
    @DisplayName("BIZ 작성, 문항, 정답은 작업과 상관없이 단계별 공유 캐시 키를 쓴다")
    void bizSharedKeys() {
        var biz = new StageCallService(null, null, false);
        assertThat(biz.cacheKey(Stage.WRITING)).isEqualTo("biz-writing");
        assertThat(biz.cacheKey(Stage.QUESTIONS)).isEqualTo("biz-questions");
        assertThat(biz.cacheKey(Stage.ANSWER)).isEqualTo("biz-answer");
        assertThat(biz.cacheKey(Stage.BLUEPRINT)).isEqualTo("bp-biz");
    }

    @Test
    @DisplayName("DEV 는 그대로: 설계도만 공유 키, 나머지는 작업 정보가 없으면 키 없음")
    void devKeysUnchanged() {
        var dev = new StageCallService(null, null, true);
        assertThat(dev.cacheKey(Stage.BLUEPRINT)).isEqualTo("bp-dev");
        assertThat(dev.cacheKey(Stage.WRITING)).isNull();
        assertThat(dev.cacheKey(Stage.CODE)).isNull();
    }
}
