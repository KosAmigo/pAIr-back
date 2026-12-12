package com.pair.infra.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pair.global.config.PairProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ModelJudgeTest {

    @Test
    void claudeJudgeTurnsPromptCacheOff() {
        assertThat(callHint("claude-haiku-4-5")).isSameAs(ModelClient.CacheHint.OFF);
    }

    @Test
    void claudeJudgeKeepsDefaultHintWhenCacheIsOn() {
        assertThat(ModelJudge.cacheHint("claude-haiku-4-5", true)).isNull();
    }

    @Test
    void openAiJudgeKeepsDefaultHint() {
        assertThat(callHint("gpt-5.1")).isNull();
    }

    @Test
    void claudeCacheFlagIsPassedThroughTheJudgeCall() {
        ModelClient client = mock(ModelClient.class);
        when(client.json(any(), any(), any(), any(), any(), anyInt(), any(), any()))
                .thenReturn(new ModelClient.Result<>("ok", 1, 1, 0, 0, false));
        new ModelJudge("test", new PairProperties.Model("claude-haiku-4-5", "low", 1000, 1), client, true).judge("sys", "prefix", "user", String.class);

        ArgumentCaptor<ModelClient.CacheHint> hint = ArgumentCaptor.forClass(ModelClient.CacheHint.class);
        verify(client).json(eq("claude-haiku-4-5"), eq("sys"), eq("prefix"), eq("user"), eq(String.class), eq(1000), eq("low"), hint.capture());
        assertThat(hint.getValue()).isNull();
    }

    private static ModelClient.CacheHint callHint(String model) {
        ModelClient client = mock(ModelClient.class);
        when(client.json(any(), any(), any(), any(), any(), anyInt(), any(), any()))
                .thenReturn(new ModelClient.Result<>("ok", 1, 1, 0, 0, false));
        ModelJudge judge = new ModelJudge("test", new PairProperties.Model(model, "low", 1000, 1), client);

        judge.judge("sys", "prefix", "user", String.class);

        ArgumentCaptor<ModelClient.CacheHint> hint = ArgumentCaptor.forClass(ModelClient.CacheHint.class);
        verify(client).json(eq(model), eq("sys"), eq("prefix"), eq("user"), eq(String.class), eq(1000), eq("low"), hint.capture());
        return hint.getValue();
    }
}
