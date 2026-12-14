package com.pair.domain.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pair.domain.exam.dto.VisionEventRequest;
import com.pair.domain.exam.entity.ExamParticipant;
import com.pair.domain.exam.entity.ExamSession;
import com.pair.domain.exam.entity.ProctorEvent;
import com.pair.domain.exam.repository.ExamParticipantRepository;
import com.pair.domain.exam.repository.ProctorEventRepository;

/** 추론 서버 웹캠 이벤트의 faces·shoulders 저장: 처음 이벤트는 그대로, 마무리(final) 이벤트는 덮어쓴다 */
class VisionEventFaceServiceTest {

    static final Instant NOW = Instant.parse("2026-12-01T01:00:00Z");
    static final String KEY = "AAAAAAAAAAAAAAAAAAAAAA";
    static final String CLIENT_ID = "v0123456789abcdef0123456789abcdef";

    final ObjectMapper json = new ObjectMapper();
    ExamParticipantRepository participants = mock(ExamParticipantRepository.class);
    ProctorEventRepository events = mock(ProctorEventRepository.class);
    ParticipantProgressService progress = mock(ParticipantProgressService.class);
    VisionSessionService vision = mock(VisionSessionService.class);
    ExamParticipant participant = mock(ExamParticipant.class);
    ExamSession session = mock(ExamSession.class);
    VisionEventService service;
    ProctorEvent saved;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new VisionEventService(participants, events, progress, vision, json, clock, mock(PlatformTransactionManager.class),
                mock(VisionRelayService.class));
        when(participants.findByVisionKey(KEY)).thenReturn(Optional.of(participant));
        when(participant.getId()).thenReturn(7L);
        when(participant.getSession()).thenReturn(session);
        when(session.getEndsAt()).thenReturn(NOW.plusSeconds(3600));
        when(vision.isActive(session)).thenReturn(true);
        when(progress.of(participant)).thenReturn(new ParticipantProgressService.Progress(NOW.minusSeconds(1800), null, Map.of(), Map.of(), List.of()));
        when(events.countByParticipantId(7L)).thenReturn(0L);
        when(events.saveAndFlush(any(ProctorEvent.class))).thenAnswer(inv -> {
            saved = inv.getArgument(0);
            return saved;
        });
        when(events.findByParticipantIdAndClientId(7L, CLIENT_ID)).thenAnswer(inv -> Optional.ofNullable(saved));
    }

    private VisionEventRequest request(String type, String detailJson, boolean isFinal, int durationMs) throws Exception {
        return new VisionEventRequest(CLIENT_ID, KEY, type, "PC_CAM", NOW.minusSeconds(60).toEpochMilli(), durationMs, 0.9,
                json.readTree(detailJson), isFinal, "r1");
    }

    private static String face(long recvMs) {
        return "{\"recvMs\":%d,\"x0\":0.2,\"y0\":0.1,\"x1\":0.6,\"y1\":0.7,\"yaw\":-32.5,\"pitch\":4.0,\"leftEar\":{\"x\":0.25,\"y\":0.4},\"rightEar\":null}".formatted(recvMs);
    }

    @Test
    @DisplayName("얼굴 48개를 실은 이벤트도 detail 길이 제한(4,000자)에 걸리지 않고 저장된다")
    void manyFacesNotRejectedByDetailLimit() throws Exception {
        StringBuilder faces = new StringBuilder("[");
        for (int i = 1; i <= 48; i++) faces.append(i > 1 ? "," : "").append(face(i * 1000L));
        service.receive(request("HEAD_TURN", "{\"state\":\"x\",\"faces\":" + faces + "]}", true, 9000));
        assertThat(EventFaceService.readFaces(json, saved.getDetail())).hasSize(48);
    }

    @Test
    @DisplayName("마무리(final) 이벤트가 오면 먼저 저장된 얼굴·어깨를 구간 전체로 덮어쓴다")
    void finalOverwrites() throws Exception {
        service.receive(request("TORSO_SHIFT", "{\"faces\":[" + face(1000) + "]}", false, 3000));
        service.receive(request("TORSO_SHIFT", "{\"faces\":[" + face(1000) + "," + face(2000) + "],\"shoulders\":[{\"recvMs\":1,\"cx\":0.5,\"cy\":0.8,\"width\":0.4}]}", true, 9000));
        assertThat(EventFaceService.readFaces(json, saved.getDetail())).extracting(f -> f.recvMs()).containsExactly(1000L, 2000L);
        assertThat(EventFaceService.readShoulders(json, saved.getDetail())).hasSize(1);
        assertThat(json.readTree(saved.getDetail()).path("rulesVersion").asText()).isEqualTo("r1");
    }

    @Test
    @DisplayName("final 이 아닌 재전송은 바꾸지 않고, 좌표 없는 final 은 기존 좌표를 지우지 않는다")
    void nonFinalAndEmptyFinalKeep() throws Exception {
        service.receive(request("HEAD_TURN", "{\"faces\":[" + face(1000) + "]}", false, 3000));
        service.receive(request("HEAD_TURN", "{\"faces\":[" + face(5000) + "]}", false, 4000));
        assertThat(EventFaceService.readFaces(json, saved.getDetail())).extracting(f -> f.recvMs()).containsExactly(1000L);
        service.receive(request("HEAD_TURN", "{}", true, 9000));
        assertThat(EventFaceService.readFaces(json, saved.getDetail())).hasSize(1);
    }
}
