package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.pair.global.config.AiKeyProperties;

import io.micrometer.observation.ObservationRegistry;

/** 모델 호출 관측(스팬, 호출 시간, 토큰 지표)을 위해 앱의 ObservationRegistry 가 Spring AI 모델에 실제로 들어가는지 */
class SpringAiObservationTest {

    private static final AiKeyProperties KEYS = new AiKeyProperties("sk-test", "sk-ant-test");

    @Test
    @DisplayName("OpenAI 모델은 넘겨 준 ObservationRegistry 를 쓴다")
    void openAiModelUsesTheGivenRegistry() {
        ObservationRegistry registry = ObservationRegistry.create();

        var model = SpringAi.openAi(KEYS, registry);

        assertThat(ReflectionTestUtils.getField(model, "observationRegistry")).isSameAs(registry);
    }

    @Test
    @DisplayName("Anthropic 모델은 넘겨 준 ObservationRegistry 를 쓴다")
    void anthropicModelUsesTheGivenRegistry() {
        ObservationRegistry registry = ObservationRegistry.create();

        var model = SpringAi.anthropic(KEYS, "medium", registry);

        assertThat(ReflectionTestUtils.getField(model, "observationRegistry")).isSameAs(registry);
    }

    @Test
    @DisplayName("레지스트리를 안 넘기면 아무것도 기록하지 않는 NOOP 을 쓴다")
    void defaultsToNoop() {
        assertThat(ReflectionTestUtils.getField(SpringAi.openAi(KEYS), "observationRegistry")).isSameAs(ObservationRegistry.NOOP);
    }
}
