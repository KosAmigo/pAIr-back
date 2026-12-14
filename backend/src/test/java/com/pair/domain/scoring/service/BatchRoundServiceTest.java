package com.pair.domain.scoring.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.pair.infra.ai.BatchClient;

class BatchRoundServiceTest {

    BatchClient batch = mock(BatchClient.class);

    private BatchCallService.Pending pending(String id, String kind, String model) {
        return new BatchCallService.Pending(id, kind, model, JsonNodeFactory.instance.objectNode());
    }

    @Test
    void 요청은_모델별_묶음에_들어가고_번호표가_앞에_붙는다() {
        Map<String, List<BatchClient.Req>> groups = new LinkedHashMap<>();

        String a = BatchRoundService.add(groups, "j7_", pending("u0-claude-1", "claude", "claude-haiku-5-5"));
        String b = BatchRoundService.add(groups, "", pending("u0-openai-1", "openai", "gpt-6.1-terra"));

        assertThat(a).isEqualTo("claude");
        assertThat(b).isEqualTo("openai:gpt-6.1-terra");
        assertThat(groups.get("claude")).extracting(BatchClient.Req::customId).containsExactly("j7_u0-claude-1");
        assertThat(groups.get("openai:gpt-6.1-terra")).extracting(BatchClient.Req::customId).containsExactly("u0-openai-1");
    }

    @Test
    void 일부만_만들어지고_실패하면_만든_배치를_취소하고_예외를_그대로_던진다() {
        Map<String, List<BatchClient.Req>> groups = new LinkedHashMap<>();
        BatchRoundService.add(groups, "", pending("c", "claude", "claude-haiku-5-5"));
        BatchRoundService.add(groups, "", pending("o", "openai", "gpt-6.1-terra"));
        when(batch.anthropicCreate(anyList())).thenReturn("msgbatch_1");
        when(batch.openaiCreate(anyList())).thenThrow(new IllegalStateException("openai 실패"));

        assertThatThrownBy(() -> BatchRoundService.createAll(batch, groups)).hasMessage("openai 실패");

        verify(batch).anthropicCancel("msgbatch_1");
        verify(batch, never()).openaiCancel(anyString());
    }

    @Test
    void 모두_만들어지면_묶음_이름과_배치_번호를_돌려준다() {
        Map<String, List<BatchClient.Req>> groups = new LinkedHashMap<>();
        BatchRoundService.add(groups, "", pending("c", "claude", "claude-haiku-5-5"));
        when(batch.anthropicCreate(anyList())).thenReturn("msgbatch_9");

        assertThat(BatchRoundService.createAll(batch, groups)).containsExactly(Map.entry("claude", "msgbatch_9"));
    }

    @Test
    void 취소가_실패해도_흐름을_멈추지_않는다() {
        org.mockito.Mockito.doThrow(new IllegalStateException("취소 실패")).when(batch).anthropicCancel("x");

        BatchRoundService.cancelQuietly(batch, "claude", "x");

        verify(batch).anthropicCancel("x");
    }
}
