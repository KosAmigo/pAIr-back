package com.pair.domain.exam.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.pair.domain.exam.entity.ProctorEvent;

class ProctorEventResponseTest {

    private static final Instant NOW = Instant.parse("2026-12-02T01:00:00Z");

    private static ProctorEvent camEvent(ProctorEvent.Type type, String clientId) {
        ProctorEvent e = new ProctorEvent(1L, type, NOW, 4500, new BigDecimal("1.00"), "{}", NOW);
        e.assignClientId(clientId);
        return e;
    }

    @Test
    void 서버가_감지한_카메라_이벤트는_사진이_없어도_업로드_실패가_아니다() {
        // 추론 서버 clientId: "v" + 소문자 16진수 32자
        ProctorEvent e = camEvent(ProctorEvent.Type.HEAD_TURN, "v" + "a1b2c3d4e5f60718293a4b5c6d7e8f90");

        assertThat(ProctorEventResponse.from(e).snapshotMissing()).isNull();
    }

    @Test
    void 브라우저가_올린_카메라_이벤트에_사진이_없으면_업로드_실패다() {
        ProctorEvent e = camEvent(ProctorEvent.Type.HEAD_TURN, "3f2b8c1e-9a47-4d0e-8b65-1c2d3e4f5a6b");

        assertThat(ProctorEventResponse.from(e).snapshotMissing()).isEqualTo("UPLOAD_FAILED");
    }

    @Test
    void clientId가_없는_옛_카메라_이벤트도_업로드_실패다() {
        ProctorEvent e = camEvent(ProctorEvent.Type.HEAD_TURN, null);

        assertThat(ProctorEventResponse.from(e).snapshotMissing()).isEqualTo("UPLOAD_FAILED");
    }

    @Test
    void 상한_초과는_서버_감지_이벤트가_아니면_그대로_표시한다() {
        ProctorEvent e = camEvent(ProctorEvent.Type.HEAD_TURN, "3f2b8c1e-9a47-4d0e-8b65-1c2d3e4f5a6b");
        e.skipSnapshot(ProctorEvent.SnapshotSkipReason.LIMIT_EXCEEDED);

        assertThat(ProctorEventResponse.from(e).snapshotMissing()).isEqualTo("LIMIT_EXCEEDED");
    }
}
